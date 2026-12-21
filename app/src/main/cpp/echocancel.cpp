#include <jni.h>

#include "webrtc/api/audio/audio_processing.h"

#define FN(name) Java_dev_omalauncher_audio_EchoCanceller_##name

namespace {

constexpr int RATE = 16000;
constexpr int CHUNK = RATE / 100;

struct Canceller {
    rtc::scoped_refptr<webrtc::AudioProcessing> apm;
    webrtc::StreamConfig shape{RATE, 1};
};

Canceller *of(jlong handle) { return reinterpret_cast<Canceller *>(handle); }

}

extern "C" JNIEXPORT jlong JNICALL FN(create)(JNIEnv *, jclass) {
    auto *c = new Canceller();
    c->apm = webrtc::AudioProcessingBuilder().Create();
    if (!c->apm) {
        delete c;
        return 0;
    }
    webrtc::AudioProcessing::Config config;
    config.echo_canceller.enabled = true;
    config.echo_canceller.mobile_mode = false;
    config.high_pass_filter.enabled = true;
    config.noise_suppression.enabled = false;
    config.gain_controller1.enabled = false;
    config.gain_controller2.enabled = false;
    c->apm->ApplyConfig(config);
    c->apm->Initialize();
    return reinterpret_cast<jlong>(c);
}

extern "C" JNIEXPORT jint JNICALL FN(played)(JNIEnv *env, jclass, jlong handle, jfloatArray chunk) {
    Canceller *c = of(handle);
    if (!c || env->GetArrayLength(chunk) != CHUNK) return -1;
    float samples[CHUNK];
    env->GetFloatArrayRegion(chunk, 0, CHUNK, samples);
    float *channels[] = {samples};
    return c->apm->ProcessReverseStream(channels, c->shape, c->shape, channels);
}

extern "C" JNIEXPORT jint JNICALL FN(heard)(JNIEnv *env, jclass, jlong handle, jfloatArray chunk, jint delay) {
    Canceller *c = of(handle);
    if (!c || env->GetArrayLength(chunk) != CHUNK) return -1;
    float samples[CHUNK];
    env->GetFloatArrayRegion(chunk, 0, CHUNK, samples);
    float *channels[] = {samples};
    c->apm->set_stream_delay_ms(delay);
    int result = c->apm->ProcessStream(channels, c->shape, c->shape, channels);
    env->SetFloatArrayRegion(chunk, 0, CHUNK, samples);
    return result;
}

extern "C" JNIEXPORT jintArray JNICALL FN(statistics)(JNIEnv *env, jclass, jlong handle) {
    Canceller *c = of(handle);
    jintArray out = env->NewIntArray(2);
    if (!c || !out) return out;
    webrtc::AudioProcessingStats stats = c->apm->GetStatistics();
    jint values[] = {stats.delay_ms.value_or(-1), static_cast<jint>(stats.echo_return_loss_enhancement.value_or(-100.0))};
    env->SetIntArrayRegion(out, 0, 2, values);
    return out;
}

extern "C" JNIEXPORT void JNICALL FN(destroy)(JNIEnv *, jclass, jlong handle) { delete of(handle); }
