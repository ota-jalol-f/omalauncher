package dev.omalauncher.translation

import dev.omalauncher.voice.ModelFiles

internal object Firefox {
    private const val CDN = "https://firefox-settings-attachments.cdn.mozilla.net/"

    private fun part(
        name: String,
        location: String,
        size: Long,
        sha256: String,
    ) = ModelFiles.Part("$name.zst", CDN + location, size, sha256)

    val packs =
        listOf(
            Pack(
                "de",
                Direction("de", "en", "model.deen.intgemm.alphas.bin.zst", "vocab.deen.spm.zst", null, "lex.50.50.deen.s2t.bin.zst"),
                Direction("en", "de", "model.ende.intgemm.alphas.bin.zst", "vocab.ende.spm.zst", null, "lex.50.50.ende.s2t.bin.zst"),
                listOf(
                    part("lex.50.50.deen.s2t.bin", "main-workspace/translations-models-v2/87ba9213-f69e-4e31-9251-aa2e297d1f26.zst", 1953706, "a308bd1cae2bf372a352d2e37b9ba286616d2cf386d14bdf848b54f8eb1d7408"),
                    part("lex.50.50.ende.s2t.bin", "main-workspace/translations-models-v2/7b8929f7-c5c2-4869-9193-12821a86354d.zst", 1696246, "a483b34d541dc8d4097cbfafbb188d68ee54d68368b96ed2e3d1e16bcfad40aa"),
                    part("model.deen.intgemm.alphas.bin", "main-workspace/translations-models-v2/172680a0-ffd1-4c00-8b35-216898c4f462.zst", 21611407, "1a1d3db174f2e555a2d5d11abc303cc839a84dace2de1dcc46d65e3a217d3a7c"),
                    part("model.ende.intgemm.alphas.bin", "main-workspace/translations-models-v2/210d5dea-12cc-4960-9f6a-aa21740c6735.zst", 22461496, "db0fa25f3767efdf913ad7d213adf51702a87fb9b07f5e6c64fc4dc13c2eb2cf"),
                    part("vocab.deen.spm", "main-workspace/translations-models-v2/3187809f-ec68-4da1-8149-f9c4b0f36644.zst", 352776, "688bd61fce9ff1a1f93b81f0f039f9a850a3f345b0a82e044a743ff48b71ffbc"),
                    part("vocab.ende.spm", "main-workspace/translations-models-v2/a850d21e-c220-45ea-b978-a826a9248e64.zst", 352776, "688bd61fce9ff1a1f93b81f0f039f9a850a3f345b0a82e044a743ff48b71ffbc"),
                ),
            ),
            Pack(
                "es",
                Direction("es", "en", "model.esen.intgemm.alphas.bin.zst", "vocab.esen.spm.zst", null, "lex.50.50.esen.s2t.bin.zst"),
                Direction("en", "es", "model.enes.intgemm.alphas.bin.zst", "vocab.enes.spm.zst", null, "lex.50.50.enes.s2t.bin.zst"),
                listOf(
                    part("lex.50.50.enes.s2t.bin", "main-workspace/translations-models-v2/51318160-1249-451f-80fb-12e61f8c1def.zst", 1687731, "0dd2945dc8a5bbccad6fb1e1dfce137d363de839f4492cab717f60f1f38c09e6"),
                    part("lex.50.50.esen.s2t.bin", "main-workspace/translations-models-v2/64f16997-3cf3-4cc8-a069-b143760b1173.zst", 1880457, "5c3aae52d8fddeb2e09098171cdecf059ea453474633edcebc77375b04cbcaee"),
                    part("model.enes.intgemm.alphas.bin", "main-workspace/translations-models-v2/1d705201-9be0-40c4-a0b4-18d1e3973777.zst", 22085725, "ce7ba731d3352d7e595d96ed4fac513744568eaf9a271daf90b5fa8fa33b195d"),
                    part("model.esen.intgemm.alphas.bin", "main-workspace/translations-models-v2/fccccf6a-6d29-407d-82a5-0cf73b23d892.zst", 22849210, "7d1a512f3d3c420a0d87e52dccf6c83bf7eba7f4c54608824d3f86b757993a3e"),
                    part("vocab.enes.spm", "main-workspace/translations-models-v2/b2b5907b-8759-4cc8-a721-89c283e6e45b.zst", 348996, "76b9ef220b22cec379f097852ca6312cabf065d5ddfb05149d5af31aa050ec22"),
                    part("vocab.esen.spm", "main-workspace/translations-models-v2/2239f64b-dfc4-41c1-9e06-d532dce7b246.zst", 348996, "76b9ef220b22cec379f097852ca6312cabf065d5ddfb05149d5af31aa050ec22"),
                ),
            ),
            Pack(
                "fr",
                Direction("fr", "en", "model.fren.intgemm.alphas.bin.zst", "vocab.fren.spm.zst", null, "lex.50.50.fren.s2t.bin.zst"),
                Direction("en", "fr", "model.enfr.intgemm.alphas.bin.zst", "vocab.enfr.spm.zst", null, "lex.50.50.enfr.s2t.bin.zst"),
                listOf(
                    part("lex.50.50.enfr.s2t.bin", "main-workspace/translations-models-v2/bff0d10a-d07a-4873-a5a7-a6b7af42bf86.zst", 1703263, "371c84ca05d528013638c4c19c24fb12a15cbe9208239e599498539467a0436e"),
                    part("lex.50.50.fren.s2t.bin", "main-workspace/translations-models-v2/7238348a-b118-40f8-9e17-327fb54b2dc8.zst", 1959170, "97d54df5179b2c7909eb075367765829f6a17ac2304ba3dba28accff09fe26e2"),
                    part("model.enfr.intgemm.alphas.bin", "main-workspace/translations-models-v2/570d07a3-d360-430f-bbb4-37d89715bcfb.zst", 22542574, "98c229b4f356565fec4cd9ba9374b1fa0216965addeef7ca250d4a3ed4a396eb"),
                    part("model.fren.intgemm.alphas.bin", "main-workspace/translations-models-v2/3a84a714-bfc7-4e52-81a1-b08d5d9421d2.zst", 22712124, "aba908645fa802706cf9ab0bcbf95a6b1ff1281e65402c9225893c923bd73f9a"),
                    part("vocab.enfr.spm", "main-workspace/translations-models-v2/faa168f7-1b8d-4d29-9267-cc5e1bac3c73.zst", 348946, "61c982758a3e7dc880a8dbc11aaf0fb04a1e4f5d2d7a36ee11bc419323f2ca80"),
                    part("vocab.fren.spm", "main-workspace/translations-models-v2/671f09a0-12a2-436e-94d8-2575a4594c2a.zst", 348946, "61c982758a3e7dc880a8dbc11aaf0fb04a1e4f5d2d7a36ee11bc419323f2ca80"),
                ),
            ),
            Pack(
                "ja",
                Direction("ja", "en", "model.jaen.intgemm.alphas.bin.zst", "vocab.jaen.spm.zst", null, "lex.50.50.jaen.s2t.bin.zst"),
                Direction("en", "ja", "model.enja.intgemm.alphas.bin.zst", "srcvocab.enja.spm.zst", "trgvocab.enja.spm.zst", "lex.50.50.enja.s2t.bin.zst"),
                listOf(
                    part("lex.50.50.enja.s2t.bin", "main-workspace/translations-models-v2/83e22dc9-40c4-4ac1-8c25-5d3877b5f628.zst", 1751977, "8954d5b63432366992b22ad2aaa11895e2643014835049fe677655540a705915"),
                    part("lex.50.50.jaen.s2t.bin", "main-workspace/translations-models-v2/55f9a9f0-891f-448b-85b7-d62488b45b1e.zst", 3359102, "571403c44adfa4d545e9e4d537e0e7e56ab6bc3858669db7545c70b0bf39f31e"),
                    part("model.enja.intgemm.alphas.bin", "main-workspace/translations-models-v2/a01a5318-41c7-4266-8fe1-66c105d6d711.zst", 32431590, "f92259b9904812350b71f440c3328f3e2e856f31c1a3ab6002756380dd908e00"),
                    part("model.jaen.intgemm.alphas.bin", "main-workspace/translations-models-v2/74c6f502-909a-4683-a5f3-e1283ad086a9.zst", 31973916, "dadb385632174c77ab57c130c9e3cab1cd1a6874fe85b799a8b0af439fe78c91"),
                    part("srcvocab.enja.spm", "main-workspace/translations-models-v2/d10e4482-b9ba-4565-ab44-5ba3cebcf94b.zst", 345747, "dd1e93d625d9a8d8a42f75255343f302ea37527933eda1a490652b66a7408a64"),
                    part("trgvocab.enja.spm", "main-workspace/translations-models-v2/e54d177c-1131-4fbf-90ea-6741a98d6675.zst", 361180, "5384abf34f0e1298f795bd14909a577272059041e60f91a5eb10500e35d0ee98"),
                    part("vocab.jaen.spm", "main-workspace/translations-models-v2/9c331ae2-c079-425a-908b-c1a3192dcfaa.zst", 617539, "f41f32e36f879643a47fedbd0616fa12f416da62e23af8620ee4fc7705217acc"),
                ),
            ),
            Pack(
                "ko",
                Direction("ko", "en", "model.koen.intgemm.alphas.bin.zst", "vocab.koen.spm.zst", null, "lex.50.50.koen.s2t.bin.zst"),
                Direction("en", "ko", "model.enko.intgemm.alphas.bin.zst", "srcvocab.enko.spm.zst", "trgvocab.enko.spm.zst", "lex.50.50.enko.s2t.bin.zst"),
                listOf(
                    part("lex.50.50.enko.s2t.bin", "main-workspace/translations-models-v2/81fc59a3-084c-4885-86d3-6636ab74ae79.zst", 2451078, "d98258e56fd35c59555836286aeb4278df8275ee8b5eed314003d0895e93cc40"),
                    part("lex.50.50.koen.s2t.bin", "main-workspace/translations-models-v2/fbd16dc3-f550-4754-9b0b-ba88120ff8cc.zst", 3119058, "e09289af785ede03003a4ba0671095711211e203a0c10b966be0bb61d7c62010"),
                    part("model.enko.intgemm.alphas.bin", "main-workspace/translations-models-v2/bcc59468-c032-43c4-9539-6e14fc2707f3.zst", 33362245, "27a1ff5306d9325192e19bec69ad7ca870208937701602cdd259f49d53353fe6"),
                    part("model.koen.intgemm.alphas.bin", "main-workspace/translations-models-v2/f4de8251-2ac0-4a4d-b0d4-d229ef050314.zst", 31458175, "439031098a88a1975b0d3bfaccf99ea5a6c8448345a54e64ac9e1f032af07e7f"),
                    part("srcvocab.enko.spm", "main-workspace/translations-models-v2/16b94e20-f11a-49fe-81fd-762d86b5ad69.zst", 345003, "5d8d6196ece8c45747b78dfeea1364dc4097271ff04aea81364aa6133c080d50"),
                    part("trgvocab.enko.spm", "main-workspace/translations-models-v2/727c6d70-15ca-4e86-8310-d6303efbb893.zst", 348381, "0e9e37fe978a94ffa908180719517121d95b751012306976edf4e64f246ba78c"),
                    part("vocab.koen.spm", "main-workspace/translations-models-v2/38107fa5-ef4b-4eb8-b6a7-8ef468b61121.zst", 595536, "0ada2b1c9fde85c727ee88d702d1444f9ae427fa85a5bc269035b936ba4a6673"),
                ),
            ),
            Pack(
                "ru",
                Direction("ru", "en", "model.ruen.intgemm.alphas.bin.zst", "vocab.ruen.spm.zst", null, "lex.50.50.ruen.s2t.bin.zst"),
                Direction("en", "ru", "model.enru.intgemm.alphas.bin.zst", "vocab.enru.spm.zst", null, "lex.50.50.enru.s2t.bin.zst"),
                listOf(
                    part("lex.50.50.enru.s2t.bin", "main-workspace/translations-models-v2/c846c29f-b9e0-465d-b74f-de3e022de8c7.zst", 1013057, "d7998ec23c850255c2436bab1a248944877f63bf1842e02f67e50807d172b1bf"),
                    part("lex.50.50.ruen.s2t.bin", "main-workspace/translations-models-v2/20260901210123--a88cb304-587e-4b4f-8ae2-14c56187aa8d--7ca1a627-9daa-4458-b7a1-d06b83fd952b.zst", 1553356, "e22557093855eb6e81170ffd91512fa49eac4bd17ffb1159eedc4339c6638aca"),
                    part("model.enru.intgemm.alphas.bin", "main-workspace/translations-models-v2/bcb1b4a7-3a6a-4974-86f6-76f39b1adf28.zst", 21044601, "a55b2af86653d6e5f4501c674f3806535734f93540e83db19bffdafe456d0887"),
                    part("model.ruen.intgemm.alphas.bin", "main-workspace/translations-models-v2/20260901210120--f62bc4c8-4ab7-4393-ba90-c6424e407eed--df7c8cfe-6ab9-457c-940a-d4436ed73b9f.zst", 22222762, "7ea801682242498cb1ab3fcd7c17ed78d27849608cb9277781d27fe963b0c8bc"),
                    part("vocab.enru.spm", "main-workspace/translations-models-v2/e88102cf-1664-482e-a1f2-a5e1390e2584.zst", 345737, "088a38d8b5faf6315b284e3088714f70a8c79438496b15826b6c62496503c447"),
                    part("vocab.ruen.spm", "main-workspace/translations-models-v2/20260901210122--ae25ce40-fafe-4007-b46e-a6102be02380--869477ea-0384-4cda-be95-823dfc66f128.zst", 366313, "db7d5931908ba7597ec12fcbab9109c5e254c582b1fe515e7d76ab2cd36388c6"),
                ),
            ),
            Pack(
                "th",
                Direction("th", "en", "model.then.intgemm.alphas.bin.zst", "vocab.then.spm.zst", null, "lex.50.50.then.s2t.bin.zst"),
                Direction("en", "th", "model.enth.intgemm.alphas.bin.zst", "vocab.enth.spm.zst", null, "lex.50.50.enth.s2t.bin.zst"),
                listOf(
                    part("lex.50.50.enth.s2t.bin", "main-workspace/translations-models-v2/cb5e4e88-8cda-4202-afbc-a701c978c115.zst", 1202033, "6214e1e62f26be63366c4f405cc9ca1c78f272e9005a5f8a650acb71ae16bf23"),
                    part("lex.50.50.then.s2t.bin", "main-workspace/translations-models-v2/505ecdab-e15c-4c3a-8bb3-d8e81520e0e1.zst", 1646914, "5dd4e3082a661fe63f4f279f091be69a6ca21d5496849dbc9f270cab51dd14e4"),
                    part("model.enth.intgemm.alphas.bin", "main-workspace/translations-models-v2/68f6f6ce-7583-4b98-96d6-dd0e72f35073.zst", 22466990, "64245d72caec9c3e05573ae7bf39f8eb1f07285214a4e6f88b27b78df05b7cb7"),
                    part("model.then.intgemm.alphas.bin", "main-workspace/translations-models-v2/21bd4fc2-ddd2-406c-a6fe-ae65381baff8.zst", 22425194, "27c4f9cc9d2ade0cfaaf3734c667342033a6687b7831051bd8eda48e3ba272c7"),
                    part("vocab.enth.spm", "main-workspace/translations-models-v2/68945752-9714-4b84-bb03-6c475953c15c.zst", 372200, "59a73a98188bbb03d8c9ab8bd02f72058c23d7671cc0c7980df79e4850718a53"),
                    part("vocab.then.spm", "main-workspace/translations-models-v2/dc20c451-7d9f-451d-8164-c0b5fd2ef42f.zst", 372594, "d4ed7d2c170c75e9e08bc9e012b80d889018fb1d79f9945edb73907de58c5bc5"),
                ),
            ),
            Pack(
                "uk",
                Direction("uk", "en", "model.uken.intgemm.alphas.bin.zst", "vocab.uken.spm.zst", null, "lex.50.50.uken.s2t.bin.zst"),
                Direction("en", "uk", "model.enuk.intgemm.alphas.bin.zst", "vocab.enuk.spm.zst", null, "lex.50.50.enuk.s2t.bin.zst"),
                listOf(
                    part("lex.50.50.enuk.s2t.bin", "main-workspace/translations-models-v2/dc8eb360-c8ce-48e0-adfa-76c3d202fe2b.zst", 1140141, "0996c9dab7edb0ea89acd854dcc5346647945a220436b454c5cd477068ae7048"),
                    part("lex.50.50.uken.s2t.bin", "main-workspace/translations-models-v2/f2f178de-95be-447e-8c1c-18a8c52b7972.zst", 1326961, "3e4c7f4c847aba15f6bf190eea994a02faabef63ff5bc46a860045d6bfebaa30"),
                    part("model.enuk.intgemm.alphas.bin", "main-workspace/translations-models-v2/ef729bdb-748a-4a9a-9587-7d4209abf966.zst", 22275099, "ff694d02907bdb7036b291d24e32600ee3c415aca70ffde5346bd6e130ba110b"),
                    part("model.uken.intgemm.alphas.bin", "main-workspace/translations-models-v2/9d2ac72f-05c7-4054-b960-ee1835831e6c.zst", 12465964, "e396481ae9e04d359a46772ec222a164738dc2f5eac7cdb7df380940a2194df4"),
                    part("vocab.enuk.spm", "main-workspace/translations-models-v2/3220a17f-a05d-4a90-8b31-6be582725582.zst", 363469, "888881477ce96954928a993c7df7d942a712b668a701dea01a0b5e76a46773f8"),
                    part("vocab.uken.spm", "main-workspace/translations-models-v2/38730585-56ad-4a6a-a1a0-f3bc638ab0a6.zst", 344405, "4e901bd72e6b8ea9cb4d772bf599bb961cbb950458bd8db915f9a367c58db85b"),
                ),
            ),
            Pack(
                "vi",
                Direction("vi", "en", "model.vien.intgemm.alphas.bin.zst", "vocab.vien.spm.zst", null, "lex.50.50.vien.s2t.bin.zst"),
                Direction("en", "vi", "model.envi.intgemm.alphas.bin.zst", "vocab.envi.spm.zst", null, "lex.50.50.envi.s2t.bin.zst"),
                listOf(
                    part("lex.50.50.envi.s2t.bin", "main-workspace/translations-models-v2/8c1496df-6214-415f-8fff-fc909b09f2d8.zst", 1708810, "bbd8db580c380045eec351fd6a20ad0205853418fff56dbd2cc45c4c70bf4b95"),
                    part("lex.50.50.vien.s2t.bin", "main-workspace/translations-models-v2/21949f07-8131-4ccb-8b47-3c8ad47371cf.zst", 1420635, "58e1e76d4c74e19ada9e24a571104090b09df3cc785cfabbbb20f878bfe4bd56"),
                    part("model.envi.intgemm.alphas.bin", "main-workspace/translations-models-v2/b2fdb03b-d12f-47ad-b433-6a226e79e06d.zst", 24034236, "4a48edf88d1c31af324f610c5d58540e231c6eb724ba77be77b9772d8dd969cc"),
                    part("model.vien.intgemm.alphas.bin", "main-workspace/translations-models-v2/39fe7f77-a90a-4954-b9d3-801e9a7e2049.zst", 12760071, "eb86a2f722748313dc709baf74f8fdbcf75c1cd772d2d463d0f63d370addd495"),
                    part("vocab.envi.spm", "main-workspace/translations-models-v2/068c956e-df98-4a92-afd3-c9558a5112c0.zst", 342504, "f92b1bc63a78b5d6df7393bcd82116300adfc281f6dfc2b404f60f343828300f"),
                    part("vocab.vien.spm", "main-workspace/translations-models-v2/58727ad3-0e4c-4eec-ad0e-26a0f6e3c6f0.zst", 318635, "5d23256e5834fa7dbab6ad4c6a33f7482a4c3431b08e4ba10c3d9b79368cd9cb"),
                ),
            ),
            Pack(
                "zh-Hans",
                Direction("zh-Hans", "en", "model.zhen.intgemm.alphas.bin.zst", "vocab.zhen.spm.zst", null, "lex.50.50.zhen.s2t.bin.zst"),
                Direction("en", "zh-Hans", "model.enzh.intgemm.alphas.bin.zst", "srcvocab.enzh.spm.zst", "trgvocab.enzh.spm.zst", "lex.50.50.enzh.s2t.bin.zst"),
                listOf(
                    part("lex.50.50.enzh.s2t.bin", "main-workspace/translations-models-v2/900beaed-2dba-4a88-ad7c-852ec9e73f6a.zst", 2499275, "c7e4b2ee202e6cf526d07f9c5a47b759ba32b0b42a5353d3db4ee1ff3bfb5217"),
                    part("lex.50.50.zhen.s2t.bin", "main-workspace/translations-models-v2/a2261cbe-7fe7-498d-a128-c08d918b42fc.zst", 3427789, "59d9e4341d8cd4403ea1d12fc54c6100c4f25a7529df1f21f3d35952808e7d45"),
                    part("model.enzh.intgemm.alphas.bin", "main-workspace/translations-models-v2/321191b6-2c42-4bca-84ec-b7b074b67bd6.zst", 32923790, "f0c96e546b0af7c1fe84647d450b1eba0b0591c167e1ead135b334e4b54f6e08"),
                    part("model.zhen.intgemm.alphas.bin", "main-workspace/translations-models-v2/8bb74789-fad9-40e0-8f49-d3e017106138.zst", 32186434, "37af47d465cd0bfdf5cf3c6452e860c6682519a7109f86c33cf5f332a3f4cfa4"),
                    part("srcvocab.enzh.spm", "main-workspace/translations-models-v2/83278466-fec4-4944-a99d-c2372fa9de88.zst", 348078, "ec495ad8f0c80ba4eae5ac3b9a8e2ccb4a3a7becb1992efcfea5f4653ffdece1"),
                    part("trgvocab.enzh.spm", "main-workspace/translations-models-v2/84236654-1b66-42fc-9ba2-74c37f27e5eb.zst", 354994, "25c6c984a7556cb6478b9f1748ff68d8fd433c0e7d472bfdbd4d64a2dffa21f1"),
                    part("vocab.zhen.spm", "main-workspace/translations-models-v2/369efa59-d98e-4aa9-8a91-363ba16c3ba7.zst", 611595, "4f9c18c3665d995845a4e3ff71476a881a2c4257a5caf88a042237f4d1f14e58"),
                ),
            ),
            Pack(
                "zh-Hant",
                Direction("zh-Hant", "en", "model.zhen.intgemm.alphas.bin.zst", "srcvocab.zhen.spm.zst", "trgvocab.zhen.spm.zst", "lex.50.50.zhen.s2t.bin.zst"),
                Direction("en", "zh-Hant", "model.enzh.intgemm.alphas.bin.zst", "srcvocab.enzh.spm.zst", "trgvocab.enzh.spm.zst", "lex.50.50.enzh.s2t.bin.zst"),
                listOf(
                    part("lex.50.50.enzh.s2t.bin", "main-workspace/translations-models-v2/2fbf2d3e-9917-4564-8348-0bc0356de46c.zst", 1726096, "efbff0226db207c2b698b711025e8a11c19ea66fc1cea816a6d182d2d3efff9d"),
                    part("lex.50.50.zhen.s2t.bin", "main-workspace/translations-models-v2/931f8f78-1b3e-4c16-8514-2b17df2cf9cf.zst", 2360209, "45332eaa996fe1b1c00c1a9fe084dfa513d84fc963c02fa84a0e9d247593685f"),
                    part("model.enzh.intgemm.alphas.bin", "main-workspace/translations-models-v2/c21ec952-90bb-42dc-b245-7b73e90df282.zst", 32758465, "8563ada56a7a07323979057d9185e69eec530f70dbc06c1001089cb3f4c01c9f"),
                    part("model.zhen.intgemm.alphas.bin", "main-workspace/translations-models-v2/32debe3a-b7f3-4e08-a771-e0cfa573d1fa.zst", 33343885, "5409128464ba483dcc9b8a9994a232fbc3499be55c1bfc3dafc21e8219285a45"),
                    part("srcvocab.enzh.spm", "main-workspace/translations-models-v2/103d9764-f969-4c25-9ac9-ac08bc628e07.zst", 346110, "00736ec54a77532dd7c3f0c1473ed71503260465d67dc5c10d8096317ba932e4"),
                    part("srcvocab.zhen.spm", "main-workspace/translations-models-v2/981d1f3a-8b0f-4773-bde8-1fb82af4e654.zst", 354022, "7f71a3343b2ba095545e64ad7799f5b1dae978ab5dbeea0702b6ec948654bde7"),
                    part("trgvocab.enzh.spm", "main-workspace/translations-models-v2/349beae6-80c3-4e87-bfcb-4963d8f58882.zst", 350477, "41c1ce6c9e1fa4eb330dcef5abe718d2c32574d4c6a43dd37b2f22ad9907154b"),
                    part("trgvocab.zhen.spm", "main-workspace/translations-models-v2/113f0d05-ad64-4311-b74f-9366f2a8c628.zst", 347743, "48763c078bb47d9be23559a1e50971545874382fc68a51faa7a39c2ff922768b"),
                ),
            ),
        )
}
