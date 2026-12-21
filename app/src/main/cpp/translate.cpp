#include <jni.h>
#include <zstd.h>

#include <cctype>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "slimt/Frontend.hh"
#include "slimt/Io.hh"
#include "slimt/Model.hh"
#include "slimt/QMM.hh"
#include "slimt/Response.hh"
#include "slimt/Types.hh"

namespace {

struct Buffer {
  void *data = nullptr;
  size_t size = 0;
  ~Buffer() { std::free(data); }
};

struct Loaded {
  std::vector<std::unique_ptr<Buffer>> buffers;
  std::shared_ptr<slimt::Model> model;
};

thread_local std::string last_error;

std::unique_ptr<Buffer> unpack(const std::string &path) {
  FILE *f = std::fopen(path.c_str(), "rb");
  if (f == nullptr) throw std::runtime_error("can't open " + path);
  std::fseek(f, 0, SEEK_END);
  long packed_size = std::ftell(f);
  std::fseek(f, 0, SEEK_SET);
  std::vector<char> packed(static_cast<size_t>(packed_size));
  size_t got = std::fread(packed.data(), 1, packed.size(), f);
  std::fclose(f);
  if (got != packed.size()) throw std::runtime_error("can't read " + path);
  std::vector<char> raw;
  std::vector<char> chunk(ZSTD_DStreamOutSize());
  std::unique_ptr<ZSTD_DCtx, size_t (*)(ZSTD_DCtx *)> ctx(ZSTD_createDCtx(), ZSTD_freeDCtx);
  ZSTD_inBuffer in{packed.data(), packed.size(), 0};
  size_t r = 1;
  while (in.pos < in.size || r != 0) {
    ZSTD_outBuffer o{chunk.data(), chunk.size(), 0};
    r = ZSTD_decompressStream(ctx.get(), &o, &in);
    if (ZSTD_isError(r)) throw std::runtime_error("can't unpack " + path + ": " + ZSTD_getErrorName(r));
    raw.insert(raw.end(), chunk.data(), chunk.data() + o.pos);
    if (in.pos == in.size && o.pos == 0 && r != 0) throw std::runtime_error("cut short: " + path);
  }
  auto out = std::make_unique<Buffer>();
  size_t rounded = (raw.size() + 255) / 256 * 256;
  out->data = std::aligned_alloc(256, rounded);
  if (out->data == nullptr) throw std::runtime_error("out of memory for " + path);
  out->size = raw.size();
  std::memcpy(out->data, raw.data(), raw.size());
  return out;
}

size_t layers(void *model, const char *prefix) {
  size_t n = 0;
  size_t plen = std::strlen(prefix);
  for (const auto &item : slimt::io::load_items(model)) {
    if (item.name.compare(0, plen, prefix) != 0) continue;
    size_t i = plen;
    size_t v = 0;
    while (i < item.name.size() && std::isdigit(static_cast<unsigned char>(item.name[i]))) v = v * 10 + static_cast<size_t>(item.name[i++] - '0');
    if (v > n) n = v;
  }
  return n;
}

std::string text(JNIEnv *env, jstring s) {
  const char *c = env->GetStringUTFChars(s, nullptr);
  std::string out(c);
  env->ReleaseStringUTFChars(s, c);
  return out;
}

slimt::Blocking &service() {
  static slimt::Config config;
  static slimt::Blocking blocking(config);
  return blocking;
}

std::mutex translating;

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_dev_omalauncher_translation_Native_load(JNIEnv *env, jobject, jstring model, jstring vocabulary, jstring target_vocabulary, jstring shortlist) {
  try {
    auto loaded = std::make_unique<Loaded>();
    auto view = [&](jstring path) -> slimt::View {
      if (path == nullptr) return {};
      loaded->buffers.push_back(unpack(text(env, path)));
      return {.data = loaded->buffers.back()->data, .size = loaded->buffers.back()->size};
    };
    slimt::Package<slimt::View> package;
    package.model = view(model);
    package.vocabulary = view(vocabulary);
    package.target_vocabulary = view(target_vocabulary);
    package.shortlist = view(shortlist);
    slimt::Model::Config config = slimt::preset::tiny();
    config.encoder_layers = layers(package.model.data, "encoder_l");
    config.decoder_layers = layers(package.model.data, "decoder_l");
    loaded->model = std::make_shared<slimt::Model>(config, package);
    return reinterpret_cast<jlong>(loaded.release());
  } catch (const std::exception &e) {
    last_error = e.what();
    return 0;
  }
}

JNIEXPORT jbyteArray JNICALL Java_dev_omalauncher_translation_Native_translate(JNIEnv *env, jobject, jlong first, jlong second, jbyteArray source) {
  auto *a = reinterpret_cast<Loaded *>(first);
  auto *b = reinterpret_cast<Loaded *>(second);
  jsize n = env->GetArrayLength(source);
  std::string utf8(static_cast<size_t>(n), '\0');
  env->GetByteArrayRegion(source, 0, n, reinterpret_cast<jbyte *>(utf8.data()));
  std::vector<std::string> sources{std::move(utf8)};
  std::vector<slimt::Response> out;
  {
    std::lock_guard<std::mutex> lock(translating);
    out = b == nullptr ? service().translate(a->model, std::move(sources), slimt::Options{}) : service().pivot(a->model, b->model, std::move(sources), slimt::Options{});
  }
  const std::string &target = out.empty() ? std::string() : out[0].target.text;
  jbyteArray bytes = env->NewByteArray(static_cast<jsize>(target.size()));
  env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(target.size()), reinterpret_cast<const jbyte *>(target.data()));
  return bytes;
}

JNIEXPORT void JNICALL Java_dev_omalauncher_translation_Native_free(JNIEnv *, jobject, jlong handle) {
  std::lock_guard<std::mutex> lock(translating);
  slimt::qmm::forget_model_packs();
  delete reinterpret_cast<Loaded *>(handle);
}

JNIEXPORT jstring JNICALL Java_dev_omalauncher_translation_Native_error(JNIEnv *env, jobject) { return env->NewStringUTF(last_error.c_str()); }
}
