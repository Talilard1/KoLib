package dev.kolib.app.dict

/**
 * An offline dictionary KoLib can download: Wiktionary's entries for the words of one language ([words]), explained in
 * another ([explainedIn]), as xxyzz's Wiktionary dictionaries have them (github.com/xxyzz/wiktionary_stardict; the
 * entries are Wiktionary's, CC BY-SA 4.0). [entries] is how many entries it has: a word with two kinds (a noun and a
 * verb) can have two.
 */
data class DictionaryPack(val words: String, val explainedIn: String, val bytes: Long, val entries: Int, val sha256: String) {
    /** What it's known by, and kept under: "fr-en" is French words explained in English. */
    val id: String get() = "$words-$explainedIn"

    val url: String get() = "${Dictionaries.SOURCE}/$explainedIn/$words-$explainedIn.tar.zst?download=true"
}

/**
 * The offline dictionaries there are: for words in each of KoLib's languages, explained in each of them where that
 * language's Wiktionary has those words, and in English otherwise (the English Wiktionary has the most of every
 * language). There's no Korean or Romanian Wiktionary to explain words in.
 */
object Dictionaries {
    /** Where they're downloaded from: one snapshot of them, whose files and checksums are the ones below. */
    const val SOURCE = "https://huggingface.co/buckets/xxyzz/wiktionary_stardict/resolve/20261215"

    /** KoLib's languages, as the dictionaries name them (KoLib's "pt-BR" is "pt", its "zh-Hans" is "zh"). */
    val languages = listOf("en", "fr", "de", "es", "it", "nl", "pt", "ro", "ru", "ja", "ko", "zh")

    /** The dictionaries' name for a language: KoLib's "pt-BR" is "pt", "zh-Hans" is "zh"; a missing one is English. */
    fun code(language: String?): String = language?.substringBefore('-')?.substringBefore('_')?.lowercase().orEmpty().ifEmpty { "en" }

    /** Every one there is. */
    val all: List<DictionaryPack> by lazy {
        TABLE.trim().lines().map { l ->
            val (words, explainedIn, bytes, entries, sha) = l.trim().split(' ')
            DictionaryPack(words, explainedIn, bytes.toLong(), entries.toInt(), sha)
        }
    }

    fun byId(id: String?): DictionaryPack? = all.firstOrNull { it.id == id }

    fun pack(words: String, explainedIn: String): DictionaryPack? = all.firstOrNull { it.words == words && it.explainedIn == explainedIn }

    /** The languages a Wiktionary explains words in (enough of them for at least one of KoLib's languages). */
    val explaining: List<String> by lazy { languages.filter { l -> all.any { it.explainedIn == l && it.entries >= ENOUGH && it.id !in WRONG } } }

    /**
     * Fewer entries than this, and a dictionary misses too many words to be worth it: German words explained in
     * Spanish are only 4,174 entries, against 99,880 explained in English.
     */
    const val ENOUGH = 20_000

    /**
     * Ones whose words came out wrong when they were made, so they're never offered: the Japanese Wiktionary's own
     * words are listed under their first character ("家畜商" under "家"), and the Chinese one has its words in
     * traditional characters only ("貓", not "猫").
     */
    private val WRONG = setOf("ja-ja", "zh-zh")

    /**
     * The one offered for words in [words] when they're to be explained in [explainIn]: in that language if its
     * Wiktionary has enough of them ([ENOUGH]), otherwise in English.
     */
    fun offered(words: String, explainIn: String): DictionaryPack? =
        pack(words, code(explainIn))?.takeIf { it.explainedIn == "en" || (it.entries >= ENOUGH && it.id !in WRONG) } ?: pack(words, "en")

    /** The ones offered when words are to be explained in [explainIn], one for each of KoLib's languages. */
    fun offered(explainIn: String): List<DictionaryPack> = languages.mapNotNull { offered(it, explainIn) }

    // words, explained in, bytes, entries, sha-256
    private const val TABLE = """
en en 140965365 812474 97c1f44219bc5a53659cb4097f400bff7e43efc1df04ca0ea0073db833183e1b
fr en 14110456 100480 3d05a2d8861bcd26fcd77abb55f27d95618060509af702a92f3b5606985963bb
de en 19686230 99880 3e3ba8ba8ab3b3c785a3fff4a953af7c84cac72b95b03f8c3badda4356dc41f6
es en 20361963 120327 f2ddd89f954ed778956f62e391884a2452e84d4046b319643186a2aa876c7129
it en 19487916 165070 df11ee0701dc9e825e621826713ab8aada15ea845a20e57b9dd2b802fedd654c
nl en 12339871 68563 77c44fa25fea8ce277f5eb70cfb8b147ae7e4c6c5d26716a3b330071bc91b84c
pt en 14213603 75371 da94537718a4e37f06ef40ed3771d936f90d6ac40778b8cafe6c2a72709aa117
ro en 12166523 103264 b902e974dcef4be73f5b2e6e5d3eca111146f8d0529fd8e9edd3db66cf090029
ru en 23061913 64428 df4412f1ce120e554063a8aca3a7bbb83a9b5617a04d26a56cf7f703c0278bd8
ja en 25536559 124298 5b135ccada13e0c10abff9a053b2388b2accd9f2eef55efc951868658fb38d1f
ko en 10651310 56950 a7756385af29ff78a6fc5b3bdbd6aad18fec43488c0c99f874dfd0b1544ff881
zh en 37211032 194558 f1783aae3a3d0d8ce232727494273de7c5a55ef087ade5395b5598b8b805c8c6
en fr 11437742 98114 dc9be2b22f9aa169fed4f0ee30e2ba2441dfb23d6884f400d8402c374a20c801
fr fr 86304502 546683 638af12982db722d5045fea24bbdc9c8404a097a0b500c3d21fc7435e1e9a417
de fr 10645869 64362 966b71afd09a635019387860aa2102e903a204edb2ff63c2478960128afa6d3e
es fr 4268919 35561 a3ba16466b454dbc55b3620f49e295cc90c4a9ced9d6db0e23eb288bafe2bd58
it fr 11342322 232677 fd890fccd8e2ca1390def305304549c4611e64f8674c4fd8eb8072d615b4e8d6
nl fr 3419684 31909 1741fe10016c218150793639002d6dfcd5cce927709a1036dfcedd5d0d68215d
pt fr 3542976 23504 d8485ac2941a3ef30020fc2ef27401fb9d4799b5576ae9f4e3c1a52e0d51b13f
ro fr 627238 4984 ad244b207979b78ca6412dcbfcdc0ff55f18157e488662e00f2d10cd7517b78a
ru fr 6108866 47196 773cbb42dd9c376fa2e950a32d1b265cc99fb57f8e7e7ef168a7f24ad3db8f23
ja fr 2143312 12766 adef75888d4912291fa3d8a31b72ffe923e3256fd3f2bb358ac0a669efb2b8cc
ko fr 578019 5443 0be8cfc5df19c005cf8d2093cd3e0b77c2d229081846a938019a9535eb4df96a
zh fr 2096101 14268 3999d315ad1b45610477aba97a19ed6922cc59ddb3fcfec5b30fa36764e5f57f
en de 2413937 13508 9236e619c82a87a793da1d3586f506c582069962d0de7471d5c5b4780ba11686
fr de 1368358 11385 e62a516458548a88cc974968182aacd33433b32e37708a037acd57ebecd56364
de de 46005990 188313 448a1f291b14f5bf7fd53fd3887790db483f6d79efd6dac7e4e86369ddb2e57c
es de 362613 2970 8882a4acb2c7278b357c58c5751e56e7fc08af52e39501bc996e2d2f764ee152
it de 1087591 12081 d75829bef2e8f117d22c4aaad75c9549f990971aed2b3bcb2996ba45d9197d7d
nl de 151705 1108 df6f11b4ecc558c88e5bd96ce0190e406f12869137a1126c4730f40917280e4e
pt de 185999 857 c16e6dd7ae325e4112666a2187d7e44193a981b0e7b6288f13496862b4ab4410
ro de 70395 446 f250bc3e91b78a02e79b307d3fb1b26c4f6b20b24b0f0b2e1edf27603032f13c
ru de 405025 1504 b2b31cd5bde861e633957c7424d45fba352ab9334e14925af51614821b1eb474
en es 2246527 20527 8d499febcafe7110e954fb44a989820df1e4fd05af1722986d4922d4c1cde2f3
fr es 925320 9397 64a7d535ebaba08843467cc2cbfc33f5858f3fa898c03b357c8a65252e3dfc00
de es 302635 4174 f4994faf0a455907dbe149f48ad10f44d5db62713e3714086aa76837f8cc695c
es es 24368222 143939 40c836f5ed532bdc6ec568339f03a3eac4965ca8a01b720f45ef5abbe2306cb4
it es 686636 6201 065667ff0f792937017bb4b5bb5f6cd1176a8cd2eebecfc79f871e0f416174ee
nl es 142784 1926 3efd3f20ace2b0804948bb39674c185bb582e34c3421c72e309255cd3f4d82e1
pt es 733748 5431 f23da6fa07beda4275540dd83e00fe172980ab965e493b29a224123d9cab9c85
ro es 235934 1989 e5eb0b20abcbfc248dc2b556148cb14c179281182dd4de5a1fa4a084d887c13c
ru es 74983 841 8b6c3cc168bdf5ca9138b3b7552d2ba22bc82f4bde70e90fce1c3a49adee42d5
ja es 140276 2084 917152ff872f9f39700d7708075fcddbfc798f38cf7d4c96584c2f4824ef3d1b
en it 2474734 26974 1eef98ea74f2ef235b58e09d0d4fe6638ec7f368cd602b72323baa50dd5e24ab
fr it 770612 8341 586e90c4ee25cebc09a2dfda7cefb5a88f75f775b2e1eebfcebcc39a08c512ef
de it 961402 11348 7be9d34853582376585eda3c71c690ffee95f5d11773d1a98e770b939d0a65e7
es it 338612 5740 8f3e2db9752e350d9c5beddc4a1751438116b89fdb9159c350d6f3b91e9db274
it it 23854899 302774 b5f3f1b9034491e1c3f4aaaf3f6b526990838368108620a1c049713126b4700c
nl it 152349 2965 1d244f8ef67581ec317e3cf094d459ac28075cffcd341046fad5275ad8046d9a
pt it 107942 1705 b5867ad314af0c472061a28ebb0920ac17d92972e0f1d98e51752f4fca157a3c
ru it 116721 2318 e13214cdb5d74f34933e3425602fe4b83528f0896224c33d08b9479b9c598efa
ja it 246360 2845 a3edfe39d159f0e34910b697c5caded098dccd8f58b6c2413efa46188aa26ced
ko it 47107 1228 3c07a87729efce8c899f43855694222388ba223f2f13209bcb4d9f8f814319d4
zh it 213538 1839 833335e668c3f42d24e9a92a8ecc35a34e3f5ff1b4fbdf36b7596fe2c4b4a6e7
en nl 1477239 14610 7c928e5bd46b1a69f4f9183b5e2d5dec524864801c995b204f5b25fda2aaf83c
fr nl 3043769 22391 038689d0aa55e144e7bbb1ba6081335c62976cef45c61d1224844e6524982d24
de nl 828122 8262 d4047145f8a02059e6020283d356ccde87fb78ea0123c7c820871e8372cf4c11
es nl 2019611 21331 a69df6d09d9dcef7a00dc142209f5829145afd4a11da00c065b03fcf349217c4
it nl 307570 4187 d80c282c256cbc818abb32b227f8e2832e29e363d5123a6d606ee1744002f9d1
nl nl 40637825 219219 8870b3ce7bfac4459673c13d788af624305c187cc262ab041e7503c169c64e9d
pt nl 99507 1509 fc462613500663c6dd27b47c85c409f44a42b87bf4c868a0615ed936db5012d3
ru nl 364060 3058 713da87ffed86722c5f5a1809144f945db051ec1f017c41965527291cc320ba9
ja nl 133652 1567 334697b6cd6210881a13bc972948f04ea33e060dab8ac337d0402d05ecc4a706
en pt 1660648 15304 b79ac0456ac878664d166845bc0ba38de7e31ba29332ae72ce6aa0bef3d28658
fr pt 533806 5201 490eabeba029694951086d4629d6251e4ee13fca6c122c0daf81033a707688f1
de pt 590969 4558 ddfd6cd86956d68788e533e11205b70a38e4ff96dbc331dc765e71765a30da52
es pt 766301 9594 7a638e22df5b0ba14124b582a7653a2314acd040303c1328a056cbc7d6a3d234
it pt 354521 4557 72f5dccc85a2af5b8ba09e4358fb89e22731126fe28b81070fd6767761b2daa7
nl pt 168232 2085 f7c7a8e3bd24d30d13e3c6218fa1a6c5060c175353fd52317b853c7198bbdb51
pt pt 16286411 97021 ad850bf7799d2a9ffc60fc30b1b552baffc4f64e467034f81c00b7d13c96d16c
ro pt 117130 1365 4cb906c79c4996f54e463a7791a4ef1b7c8e45c5a44b82ad7c772fe95aaca406
ru pt 350920 3006 689fee66e21d4608c951e053a33d71e8faba40cf790b960635843af62dcc3ae4
ja pt 795717 6733 6c3b6c3b9c54adddcc7de04aba9b2a4d5fbc68d07c15a2e58ea07d6cefe2e878
ko pt 52210 840 36f3de3928f901c5613f081c6892758a60d6ce7cea0cb21d8cf786bc4271bb61
zh pt 134996 2221 1d5162846a7c6ebca7d93b5d6434db1a33126dcc9381ce115316724556dee9c2
en ru 9815353 71131 390e46c2b62b414c536f3b28ee661dde515c51ae6c17ebbf1fb410f27677a86d
fr ru 3251105 32630 24125dd0b53a9313dcddf7e51d2a6ce63f7a32ab766815bfa4c3d02f906aa9c0
de ru 8639601 87749 ff35c08760a956961fa3a31371c71d9676b0d9f4db465afc727d0d3300d915ed
es ru 1802916 16644 cdaa10baf2095b4b7802de4d8b39a1b3e6f943827cd614a7e1231333b9f682c4
it ru 1568145 17181 0bf59353fcf49befd666a34af92fcb709452e8ebf07df2d3f554da9ce286bde7
nl ru 1110717 11880 e6320c0e92de25841e09e03a44212cf095e591dab4623756f70b045b251169b5
pt ru 1170457 13150 b55a9a04878fa49c60be3984c65f081d55d60194c2834d4296c8011a62ca6408
ru ru 125358717 415266 1770f6855878bef2b4cc3e0bfd31327664496eedc1ece9656ce73b220a4e3209
ja ru 1005903 8978 9509d75a5339b88dfb8859ecd20fc1845eebfc536552afc6d997c578760d5073
ko ru 401446 5325 0dc15f2f62417eeb4107133dbc734a9c80a23c87ab9d067404bb1d8c14fb4cf1
zh ru 783748 10667 737aef07192260cc059263b131752c41ee1609aa34ddda8d46b96664104f5015
en ja 8061498 66209 e70de0154eab2056a931a8965240fd5a33661b1dce47993302ecce0733cff96a
fr ja 1685865 17755 ae0fa5bcdec16da557d130860a97c60a187f0f02b2ffde27b6b854da7b9ec14a
de ja 1258392 13053 c53a6d9ef76f4de840e12c76f29379381339cdd1f25ce6c05b6c283accc80ad6
it ja 1341643 17522 6b5af329cb2e0d616d29f3108eda4451ed5166ee860b8cb86ce519dfee272604
nl ja 600432 6067 3b6800f4a06558f3294a6a7b29ebb3e2472a87fd3aa1ca64eb14608f3ca0f0b4
pt ja 945222 9466 826b4003e1355b1463018de900f02ed2471f3c9ebedff1dfe74585e74712cc8e
ro ja 328537 2916 064a50d17d338f2b4c3db3a977367f59707f568352e1b9761e386e0570a14898
ru ja 1672941 13652 ed3d55a2abfd97538e7287879871f0c0ed3b34407233d5456252022b10baa7a8
ja ja 20419413 121136 348a5d1914d593389e46b4a769c46129fb1e538d7adaa64aa58bee5fda6c9545
ko ja 2937231 29151 3e4a6178967a4e4a1a72befa8612788d8b26f558399fec871e9f48663bdbf988
zh ja 4464996 43529 83a5a10fd405f62827e98a246b101c8e4547911dd6372eacf2410f84d6f68fe5
en zh 6839242 44212 48436e94b7fda59c06e64407c28b6c77c88a6e3f1b7cdf870df39b268d9c0dd6
fr zh 6213493 124158 24cdf8d58d82b8427aebde39df15d01a67e78e193fb3641c71145506216ec26b
de zh 5962576 53736 531e7f43e5bcb727770af9a084fea256babe705d451a51b8436f8a5f2245e087
es zh 8566371 220330 bc50831d238d6e097c6cf40929ddfa3b53eef8afd34eab7616e4514945567aaf
it zh 5210969 98612 248520d401482297b62aab2d6fca789960f443dcdc96ed4e738153c2c369c25d
nl zh 1783118 14925 fe3ebc7b814b7eea89d4a58f1febd4ceac1b773ff38669ad04794ff97c71ec7d
pt zh 3746059 79733 287f5f4f9fe9f8f721ad40fed5ba516901f3ea55d0ac9449fb08f8f47d30963c
ro zh 1379916 9670 924c53f65fa6d7587fdcdafbad4e773d66e21eee8d31b3aab95ed0186a01d88a
ru zh 9452386 63582 7275ac64597cd384e06da26d9cba968d4e9d351f135fd2ee74d9e6dea8f65e29
ja zh 8512725 42782 de2385c21eb5574e13c7d79da67d88a0b2df6a2afd61725454402fd803450805
ko zh 2224628 19550 b70c51ce44d5d9b19067ee8baaa605cc5e0a645980e39919b1faceb6352b38f8
zh zh 12761634 66553 e84fbdaaec78c6a18399ee8bf22124ea50daf31d81b06319c88d6cf264d1c9b6
"""
}
