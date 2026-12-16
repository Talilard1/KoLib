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
    /**
     * Whether this is a model's guessing layer (see GuesserPart): taken out of the file at [url], made into a small
     * file of [bytes] of its own.
     */
    val guessingLayer: Boolean = false,
    private val about: () -> String,
) {
    val fileName: String get() = "$id.gguf"
    /** Whether this is a model's guesser (see AiModels.guessers), not a model to talk to. */
    val isGuesser: Boolean get() = id.endsWith("-guesser")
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

    /**
     * The layer each Qwen3.5 model was trained with to guess its next words ("multi-token prediction"): left out of
     * the files most people upload, and kept in those prithivMLmods made (Apache 2.0, like the models). Only that layer
     * is downloaded, as a small file of its own ([GuesserPart]), which works with any Qwen3.5 file of the same size.
     */
    private fun qwenGuesser(size: String, commit: String, bytes: Long, sha256: String) = AiModel(
        id = "qwen3.5-${size.lowercase()}-guesser", name = "Qwen3.5 $size", maker = "Alibaba",
        url = "https://huggingface.co/prithivMLmods/Qwen3.5-$size-MTP-GGUF/resolve/$commit/Qwen3.5-$size.Q8_0.gguf",
        bytes = bytes, sha256 = sha256, licence = "Apache 2.0", guessingLayer = true,
    ) { "" }

    /** The small model Google made to guess ahead for each Gemma 4 model ("assistant"): in llama.cpp's GGUF format, made by AtomicChat (Apache 2.0). */
    private fun gemmaGuesser(size: String, commit: String, bytes: Long, sha256: String) = AiModel(
        id = "gemma-4-${size.lowercase()}-guesser", name = "Gemma 4 $size", maker = "Google",
        url = "https://huggingface.co/AtomicChat/gemma-4-$size-it-assistant-GGUF/resolve/$commit/gemma-4-$size-it-assistant.Q8_0.gguf",
        bytes = bytes, sha256 = sha256, licence = "Apache 2.0",
    ) { "" }

    /** Each model's own guesser, where there's one: what lets a model guess its next few words, to check them all in one go. */
    val guessers: List<AiModel> = listOf(
        qwenGuesser("0.8B", "e84039e503be9c81c5bfe3f0b0d00a7636894d9d", QWEN_08_BYTES, QWEN_08_SHA),
        qwenGuesser("2B", "d4a4b305fe76ab01b541278d3078cd25c825530a", QWEN_2_BYTES, QWEN_2_SHA),
        qwenGuesser("4B", "dd65086bdcdd7a8f242a2e54cfe11caf8cd51097", QWEN_4_BYTES, QWEN_4_SHA),
        qwenGuesser("9B", "8cb5bdfc8128b40f77703e7a60c5e059ed317d32", QWEN_9_BYTES, QWEN_9_SHA),
        gemmaGuesser("E2B", "c540008a0f33650558acdc87c823f7d1591191e3", 97_817_696L, "bbb29c822cad3df242fd0f75fc0928a29e90bdd52aa1625b2d6bff476b739095"),
        gemmaGuesser("E4B", "d87ced306ffb9d82e032e60b34beef4a702e308b", 98_653_280L, "80291890b359435865beccdbbf1d7932933966f51e4f0fb3abf28f18303eac35"),
    )

    fun guesser(id: String): AiModel? = guessers.firstOrNull { it.id == id }

    /** The guesser of one of KoLib's own models: the same for the file made for the chips as for the other. */
    fun guesserOf(model: AiModel?): AiModel? = model?.id?.removeSuffix("-chips")?.let { guesser("$it-guesser") }

    /**
     * The guesser for a model whose file says [header] of it (one found online, or the user's own): by what kind of
     * model it is and its size, the same as one KoLib has a guesser for (a model made from it fits it, if less well).
     * None for one with its guesser in its file already, or one there's none for (it can still guess from the words).
     */
    fun guesserFor(header: GgufHeader): AiModel? = if (header.hasGuesser) null else when (header.arch) {
        "qwen35" -> if (header.guessLayers > 1) null else when (header.ownLayers to header.width) {
            24L to 1024L -> guesser("qwen3.5-0.8b-guesser")
            24L to 2048L -> guesser("qwen3.5-2b-guesser")
            32L to 2560L -> guesser("qwen3.5-4b-guesser")
            32L to 4096L -> guesser("qwen3.5-9b-guesser")
            else -> null
        }
        "gemma4" -> when (header.layers to header.width) {
            GEMMA_E2B -> guesser("gemma-4-e2b-guesser")
            GEMMA_E4B -> guesser("gemma-4-e4b-guesser")
            else -> null
        }
        else -> null
    }

    /**
     * Whether a device with [memory] bytes has room for a model that holds [held] bytes with its [guesser] beside it,
     * and the steps it keeps back to check its guesses.
     */
    fun roomForGuesser(held: Long, guesser: AiModel?, memory: Long): Boolean =
        ModelSearch.fit(held + (guesser?.bytes ?: 0L) + 300_000_000L, memory) != Fit.TOO_BIG

    /** How much memory a device was sold with ("8 GB"), from the little less that it reports. */
    fun soldGb(memory: Long): Int = kotlin.math.ceil(memory / 1e9 / 0.97).toInt().coerceAtLeast(1)

    // What the guessing layers come to (see tools/llama/guesser-part.py, which made them on the test computer).
    private const val QWEN_08_BYTES = 21_748_896L
    private const val QWEN_08_SHA = "b6a40d601c3ddeabb8e5463fead15cbdd1b1c1ac4e982302895194dca835d0cb"
    private const val QWEN_2_BYTES = 64_662_688L
    private const val QWEN_2_SHA = "ff441a13440a4292e722e8b830d4479bcf6a3f212813733ea3d5dd9132b2cb28"
    private const val QWEN_4_BYTES = 128_177_312L
    private const val QWEN_4_SHA = "76330efec41ad91869add64ce74d32b28f47086580fdb2230818f1d2f1fde555"
    private const val QWEN_9_BYTES = 258_559_136L
    private const val QWEN_9_SHA = "85a6028180b1888e3de74002b521c99caaec7ae8781d8719a0b4abcea221957b"
    /** Gemma 4 E2B's and E4B's layers and width. */
    private val GEMMA_E2B = 35L to 1536L
    private val GEMMA_E4B = 42L to 2560L
}
