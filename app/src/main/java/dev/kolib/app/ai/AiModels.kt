package dev.kolib.app.ai

import dev.kolib.app.tr

/** A model KoLib can download and run on the device. */
data class AiModel(
    val id: String,
    val name: String,
    val maker: String,
    /** Where its file is downloaded from. */
    val url: String,
    val bytes: Long,
    val sha256: String,
    val licence: String,
    /** How good its answers are, against the others KoLib offers: the higher, the better (and the slower). */
    val quality: Int = 0,
    /** What lets it look at pictures (its "projector"): a file of its own, downloaded when it's first needed. */
    val eyes: AiModel? = null,
    /**
     * Whether this is a model's second file, made for the graphics and AI chips (a "Q4_0" build: the kind their
     * quickest code is written for), where its first is the kind the processor runs best. Offered in its place on a
     * device with one of those chips (see [AiModels.offered]).
     */
    val forChips: Boolean = false,
    private val about: () -> String,
) {
    val fileName: String get() = "$id.gguf"
    val description: String get() = about()

    /** How much of it is held in memory as it answers. */
    val held: Long get() = ModelSearch.held(bytes, name)
}

/**
 * The models KoLib offers, the simplest first: open models (Apache 2.0) in llama.cpp's GGUF format, downloaded
 * from Hugging Face when the user asks for one. Each is a "Q4" build, the usual trade of size for quality. Three
 * of them are offered on a device: the ones that suit it best ([picks]).
 */
object AiModels {
    val all: List<AiModel> = listOf(
        AiModel(
            id = "qwen3.5-0.8b", name = "Qwen3.5 0.8B", maker = "Alibaba",
            url = "https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF/resolve/main/Qwen3.5-0.8B-Q4_K_M.gguf",
            bytes = 532_517_120L, sha256 = "bd258782e35f7f458f8aced1adc053e6e92e89bc735ba3be89d38a06121dc517",
            licence = "Apache 2.0", quality = 10,
            eyes = eyes("qwen3.5-0.8b", "https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF/resolve/main/mmproj-F16.gguf", 204_987_232L, "56e4c6cfe73b0c82e3e82bc518d7591997e61d81f723fc41a586f4fa69ea2453"),
        ) { tr("Small and quick, with rougher answers. For older phones.") },
        AiModel(
            id = "qwen3.5-2b", name = "Qwen3.5 2B", maker = "Alibaba",
            url = "https://huggingface.co/unsloth/Qwen3.5-2B-GGUF/resolve/main/Qwen3.5-2B-Q4_K_M.gguf",
            bytes = 1_280_835_840L, sha256 = "aaf42c8b7c3cab2bf3d69c355048d4a0ee9973d48f16c731c0520ee914699223",
            licence = "Apache 2.0", quality = 25,
            eyes = eyes("qwen3.5-2b", "https://huggingface.co/unsloth/Qwen3.5-2B-GGUF/resolve/main/mmproj-F16.gguf", 668_227_264L, "7035e9cb8d7c6a9681d07eef9a364783e86ea4cd73faab2eabb4f43a101830c7"),
        ) { tr("Quick, with simple but sound answers.") },
        AiModel(
            id = "gemma-4-e2b", name = "Gemma 4 E2B", maker = "Google",
            url = "https://huggingface.co/ggml-org/gemma-4-E2B-it-GGUF/resolve/main/gemma-4-E2B-it-Q4_0.gguf",
            bytes = 2_841_481_184L, sha256 = "8e30dff3ac4c8434c49a7036fa15564bdbb6044e42bf04550bf1a096ad7e6a52",
            licence = "Apache 2.0", quality = 35,
            eyes = eyes("gemma-4-e2b", "https://huggingface.co/ggml-org/gemma-4-E2B-it-GGUF/resolve/main/mmproj-gemma-4-E2B-it-Q8_0.gguf", 557_368_096L, "042cc2561806cd3b5cb5efb25cab76911e3100c43cc09d854904f921924b1429"),
        ) { tr("Good answers at a good speed. For most phones and tablets of the last few years.") },
        AiModel(
            id = "qwen3.5-4b", name = "Qwen3.5 4B", maker = "Alibaba",
            url = "https://huggingface.co/unsloth/Qwen3.5-4B-GGUF/resolve/main/Qwen3.5-4B-Q4_K_M.gguf",
            bytes = 2_740_937_888L, sha256 = "00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4",
            licence = "Apache 2.0", quality = 50,
            eyes = eyes("qwen3.5-4b", "https://huggingface.co/unsloth/Qwen3.5-4B-GGUF/resolve/main/mmproj-F16.gguf", 672_423_616L, "cd88edcf8d031894960bb0c9c5b9b7e1fea6ebee02b9f7ce925a00d12891f864"),
        ) { tr("Thoughtful answers at a fair speed.") },
        AiModel(
            id = "gemma-4-e4b", name = "Gemma 4 E4B", maker = "Google",
            url = "https://huggingface.co/ggml-org/gemma-4-E4B-it-GGUF/resolve/main/gemma-4-E4B-it-Q4_0.gguf",
            bytes = 4_590_807_392L, sha256 = "a555b900214b477d8880e7832e0b8925e139b0159640036b09fe472b6f2097f2",
            licence = "Apache 2.0", quality = 55,
            eyes = eyes("gemma-4-e4b", "https://huggingface.co/ggml-org/gemma-4-E4B-it-GGUF/resolve/main/mmproj-gemma-4-E4B-it-Q8_0.gguf", 559_874_848L, "9257f21a0f5358204b4a612cff83fad2e56412f4f607f0049331ce60c0cf9d34"),
        ) { tr("Very good answers, a little slower.") },
        AiModel(
            id = "qwen3.5-9b", name = "Qwen3.5 9B", maker = "Alibaba",
            url = "https://huggingface.co/unsloth/Qwen3.5-9B-GGUF/resolve/main/Qwen3.5-9B-Q4_K_M.gguf",
            bytes = 5_680_522_464L, sha256 = "03b74727a860a56338e042c4420bb3f04b2fec5734175f4cb9fa853daf52b7e8",
            licence = "Apache 2.0", quality = 80,
            eyes = eyes("qwen3.5-9b", "https://huggingface.co/unsloth/Qwen3.5-9B-GGUF/resolve/main/mmproj-F16.gguf", 918_166_080L, "f70dc3509053962b0d0d3ee8a7eacebf5d60aa560cad78254ae8698516ae029f"),
        ) { tr("The best answers here, and the slowest. For fast devices with plenty of memory.") },
        // The Qwen models again, in the files the graphics and AI chips run quickest: a little smaller, with answers a
        // touch rougher. (The Gemma files are this kind already.) Each sees pictures with its first file's eyes.
        AiModel(
            id = "qwen3.5-0.8b-chips", name = "Qwen3.5 0.8B", maker = "Alibaba",
            url = "https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF/resolve/main/Qwen3.5-0.8B-Q4_0.gguf",
            bytes = 507_154_688L, sha256 = "444406ddd926550c724ec18d5120a9d40ded44908a063b0e66e9a7e5464c652c",
            licence = "Apache 2.0", quality = 9, forChips = true,
            eyes = eyes("qwen3.5-0.8b", "https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF/resolve/main/mmproj-F16.gguf", 204_987_232L, "56e4c6cfe73b0c82e3e82bc518d7591997e61d81f723fc41a586f4fa69ea2453"),
        ) { tr("Small and quick, with rougher answers. For older phones.") },
        AiModel(
            id = "qwen3.5-2b-chips", name = "Qwen3.5 2B", maker = "Alibaba",
            url = "https://huggingface.co/unsloth/Qwen3.5-2B-GGUF/resolve/main/Qwen3.5-2B-Q4_0.gguf",
            bytes = 1_214_873_856L, sha256 = "cd70221bebaee0503e0f6717e174250cd7825aa88438b3aabec9ad55731d9bb1",
            licence = "Apache 2.0", quality = 24, forChips = true,
            eyes = eyes("qwen3.5-2b", "https://huggingface.co/unsloth/Qwen3.5-2B-GGUF/resolve/main/mmproj-F16.gguf", 668_227_264L, "7035e9cb8d7c6a9681d07eef9a364783e86ea4cd73faab2eabb4f43a101830c7"),
        ) { tr("Quick, with simple but sound answers.") },
        AiModel(
            id = "qwen3.5-4b-chips", name = "Qwen3.5 4B", maker = "Alibaba",
            url = "https://huggingface.co/unsloth/Qwen3.5-4B-GGUF/resolve/main/Qwen3.5-4B-Q4_0.gguf",
            bytes = 2_583_221_408L, sha256 = "298fcb5fe7a77ccc79745ae24751560c5ac56874caff4bb39b1f2055bd72b8bb",
            licence = "Apache 2.0", quality = 49, forChips = true,
            eyes = eyes("qwen3.5-4b", "https://huggingface.co/unsloth/Qwen3.5-4B-GGUF/resolve/main/mmproj-F16.gguf", 672_423_616L, "cd88edcf8d031894960bb0c9c5b9b7e1fea6ebee02b9f7ce925a00d12891f864"),
        ) { tr("Thoughtful answers at a fair speed.") },
        AiModel(
            id = "qwen3.5-9b-chips", name = "Qwen3.5 9B", maker = "Alibaba",
            url = "https://huggingface.co/unsloth/Qwen3.5-9B-GGUF/resolve/main/Qwen3.5-9B-Q4_0.gguf",
            bytes = 5_379_417_312L, sha256 = "17670346b4260ddcb0173965145155885024f3c9a4a24389a3370751edbcde24",
            licence = "Apache 2.0", quality = 79, forChips = true,
            eyes = eyes("qwen3.5-9b", "https://huggingface.co/unsloth/Qwen3.5-9B-GGUF/resolve/main/mmproj-F16.gguf", 918_166_080L, "f70dc3509053962b0d0d3ee8a7eacebf5d60aa560cad78254ae8698516ae029f"),
        ) { tr("The best answers here, and the slowest. For fast devices with plenty of memory.") },
    )

    /**
     * The models to offer on a device: on one with a graphics or AI chip ([chips]), each model's file made for them
     * where it has one; elsewhere, the file the processor runs best.
     */
    fun offered(chips: Boolean): List<AiModel> = all.filter { model ->
        if (chips) model.forChips || all.none { it.forChips && it.name == model.name } else !model.forChips
    }.sortedBy { it.quality }

    /** What lets the model [of] look at pictures: its file, downloaded from beside the model's. */
    private fun eyes(of: String, url: String, bytes: Long, sha256: String) =
        AiModel(id = "$of-eyes", name = "", maker = "", url = url, bytes = bytes, sha256 = sha256, licence = "Apache 2.0") { "" }

    fun byId(id: String?): AiModel? = all.firstOrNull { it.id == id }

    /** The small model that finds a book's passages by what they mean (see Meaning): downloaded when that's turned on. */
    val meaning = AiModel(
        id = "embeddinggemma-2", name = "EmbeddingGemma 2", maker = "Google",
        url = "https://huggingface.co/ggml-org/embeddinggemma-2-GGUF/resolve/main/embeddinggemma-2-Q8_0.gguf",
        bytes = 309_855_456L, sha256 = "2188ac1deca4b77dffefd603c2776a9d76d9d74ec01841392982ebb840b09135", licence = "Apache 2.0",
    ) { "" }

    /**
     * The most a model may hold in memory and still write at a reading pace (five or so words a second) on a
     * processor of [speed]: each word it writes means reading through all of it.
     */
    fun quickUpTo(speed: Device.Speed): Long = when (speed) {
        Device.Speed.FAST -> 7_000_000_000L
        Device.Speed.MID -> 2_400_000_000L
        Device.Speed.SLOW -> 1_200_000_000L
    }

    /** Whether [model] runs comfortably on a device with [memory] bytes of memory and a processor of [speed]. */
    fun comfortable(model: AiModel, memory: Long, speed: Device.Speed): Boolean =
        ModelSearch.fit(model.held, memory) == Fit.GOOD && model.held <= quickUpTo(speed)

    /**
     * The model to suggest: Gemma 4 E2B wherever the device runs it comfortably, as it's quick and answers well enough
     * for most of what it's asked (looking words up, lore, the chat). Elsewhere, the best one the device runs
     * comfortably (or the smallest, where it runs none).
     */
    fun bestFor(memory: Long, speed: Device.Speed, chips: Boolean = false): AiModel {
        val offered = offered(chips)
        return byId(FIRST)?.takeIf { comfortable(it, memory, speed) }
            ?: offered.filter { comfortable(it, memory, speed) }.maxByOrNull { it.quality } ?: offered.first()
    }

    /** The model suggested wherever it runs well: Gemma 4 E2B. */
    const val FIRST = "gemma-4-e2b"

    /**
     * The [count] models to offer on a device with [memory] bytes of memory and a processor of [speed], the one
     * suggested first. Then the best above it that the device runs comfortably (slower, for better answers), or where
     * there's none, the best that runs at all (slowly, or with little memory to spare). Then the next below it
     * (quicker). Where that leaves room, the others that run, the best first.
     */
    fun picks(memory: Long, speed: Device.Speed, count: Int = 3, chips: Boolean = false): List<AiModel> {
        val best = bestFor(memory, speed, chips)
        val running = offered(chips).filter { ModelSearch.fit(it.held, memory) != Fit.TOO_BIG }
        val better = running.filter { it.quality > best.quality }
        val above = better.filter { comfortable(it, memory, speed) }.maxByOrNull { it.quality } ?: better.maxByOrNull { it.quality }
        val below = running.filter { it.quality < best.quality }.maxByOrNull { it.quality }
        val others = running.filter { it != best && it != above && it != below }.sortedByDescending { it.quality }
        return (listOfNotNull(best, above, below) + others).take(count)
    }

    /** The models a small helper guesses ahead for: the bigger Qwen3.5 models (on the smaller, it gains nothing). */
    private val helped = setOf("qwen3.5-4b", "qwen3.5-4b-chips", "qwen3.5-9b", "qwen3.5-9b-chips")

    /**
     * The small models that can guess ahead for [model] (see AiHub.helperFor), the quickest on the processor first:
     * the smallest of its family, which uses the same words, token for token. None for any but the bigger Qwen3.5
     * models.
     */
    fun helpersFor(model: AiModel?): List<AiModel> = if (model?.id in helped) helpers else emptyList()

    /** Every model that can guess ahead for another, the quickest on the processor first. */
    val helpers: List<AiModel> get() = listOfNotNull(byId("qwen3.5-0.8b-chips"), byId("qwen3.5-0.8b"))

    /** The helper downloaded when guessing ahead is wanted and there's none: the quickest on the processor. */
    val helper: AiModel get() = helpers.first()

    /**
     * Whether a device with [memory] bytes has room for [model] with [helper] beside it: the helper's weights twice
     * (copied into the order that's quickest to work through), and the steps the model keeps back to check its guesses.
     */
    fun roomForHelper(model: AiModel, helper: AiModel, memory: Long): Boolean =
        ModelSearch.fit(model.held + helper.bytes * 2 + 300_000_000L, memory) != Fit.TOO_BIG

    /** How much memory a device was sold with ("8 GB"), from the little less that it reports. */
    fun soldGb(memory: Long): Int = kotlin.math.ceil(memory / 1e9 / 0.97).toInt().coerceAtLeast(1)
}
