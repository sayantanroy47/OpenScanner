// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

/**
 * The packs the project publishes (M1 1.9-04).
 *
 * Every entry is real: the repository is PaddlePaddle's own ONNX export, the URL pins the commit, and the size and
 * SHA-256 of each file were measured from that commit by `tools/ocr/fetch_pack_catalogue.py`. Approving a pack is
 * reviewing a diff of this file; there is no placeholder checksum and no host of our own to trust.
 *
 * Each file has two sources, the Hugging Face repository and a public mirror of it. Neither is trusted: the hash is.
 *
 * Hebrew is **absent on purpose**. PaddleOCR publishes no Hebrew model, and a catalogue that listed one would offer a
 * download that cannot read the language.
 */
object PackCatalogue {
    private const val HOST = "https://huggingface.co/PaddlePaddle"
    private const val MIRROR = "https://hf-mirror.com/PaddlePaddle"

    fun default(): List<LanguagePack> = listOf(
        LanguagePack(
            id = "latin",
            script = Script.LATIN,
            languageTags = LATIN_LANGUAGES,
            files = emptyList(),
            bundled = true,
        ),
        remote(
            id = "cyrillic", script = Script.CYRILLIC, repo = "cyrillic_PP-OCRv5_mobile_rec_onnx",
            commit = "2cef88145434beb8afa9dd82d77d799eb1ad7b29",
            languages = listOf("ru", "uk", "be", "bg", "sr", "mk", "kk", "ky", "mn", "tg"),
            model = 8_048_799L to "5371ee1ddaa7983cc62d0818d99e982b6804638c85e4f960d59a574094e172e5",
            dictionary = 6_991L to "5c76cc91fa98410178a09f498db10050d0ec1634a660053d3005ab7be581f501",
        ),
        remote(
            id = "greek", script = Script.GREEK, repo = "el_PP-OCRv5_mobile_rec_onnx",
            commit = "8152b89d2ee0e1d4c92decab75fe75e5e3d836b6",
            languages = listOf("el"),
            model = 7_808_735L to "2acf17fcaea2bc81b878e311e6263b8885f48bb03796f75f9f30ed3242bbaa6d",
            dictionary = 3_317L to "17d85b2fe2d2f24cd4ab07bcbc33e0c126859b956ced36e281dc65e2d0c1f0bf",
        ),
        remote(
            id = "arabic", script = Script.ARABIC, repo = "arabic_PP-OCRv5_mobile_rec_onnx",
            commit = "14aaedcd75825982689ecf5cd64ab33ee083215a",
            languages = listOf("ar", "fa", "ur", "ps", "ug"),
            model = 7_998_947L to "799113ebf267fbe742deb99eb36e8d42c9ddc5291ceacf92add41b4d52a59110",
            dictionary = 6_165L to "21368419e6c016c31db55d316d59e11c128e1913e6e6fe10287084710043d3a6",
        ),
        remote(
            id = "devanagari", script = Script.DEVANAGARI, repo = "devanagari_PP-OCRv5_mobile_rec_onnx",
            commit = "251aec19e36739540d35e2cc943f6aa7503b98e5",
            languages = listOf("hi", "mr", "ne", "sa"),
            model = 7_912_311L to "cb789212ce96c69d3e74728ae4309d179281d68cb3945d0616b67cafab41c986",
            dictionary = 5_027L to "9bd172dd26440c8ce94d1cde5d5baea6aefdc7cf3c5c8492e0beedef656d4e54",
        ),
        remote(
            id = "tamil", script = Script.TAMIL, repo = "ta_PP-OCRv5_mobile_rec_onnx",
            commit = "0db89798af0d5218fad9ea7ace0557526e9077f1",
            languages = listOf("ta"),
            model = 7_885_691L to "c6d2b682d2a0ea4cb1fccdba295976f93fd439964d16cdc666cadef531accbee",
            dictionary = 4_579L to "88a28f5a1bb30cabe38a0985cb5e6619fa4f0c7c78e57a08274674228c5219a6",
        ),
        remote(
            id = "telugu", script = Script.TELUGU, repo = "te_PP-OCRv5_mobile_rec_onnx",
            commit = "f1197c83430241c58c64b0952b3a80366d04eeba",
            languages = listOf("te"),
            model = 7_898_759L to "8238bfc46d4cffe720ed6706e3842802467343497428693ff2bfb4e6b3caa36b",
            dictionary = 4_795L to "acebbe53f1831bf28ddfed75aedf58225d7aa5d09100c1d5a9140a2a53b137ce",
        ),
        remote(
            id = "thai", script = Script.THAI, repo = "th_PP-OCRv5_mobile_rec_onnx",
            commit = "1d4adbbafb1034a2fd6618498575b81ea7b69f69",
            languages = listOf("th"),
            model = 7_891_015L to "27618be66018f8598ac0a526a593f9f1cebf794e7eded93428e8fb016e537f5f",
            dictionary = 4_667L to "f6ba7fefc38ca1ff398ddafa75d67d16e0b3757c4e6c833adffee98a981766c9",
        ),
        remote(
            id = "korean", script = Script.KOREAN, repo = "korean_PP-OCRv5_mobile_rec_onnx",
            commit = "5c6f574b8e2230adf4287b33e736d71b9fabd28e",
            languages = listOf("ko"),
            model = 13_418_787L to "92f0b7785e64fc9090106a241cf4c1eb97472824558272751b88a2a4476d3a08",
            dictionary = 96_039L to "f757fa1c40e99edcf27e9cce879b93eb2a51fa46f5ef39095689b8c37dd75998",
        ),
        remote(
            id = "chinese", script = Script.CJK, repo = "PP-OCRv5_mobile_rec_onnx",
            commit = "ed152b8b495f84de93cda5709d768548a9127622",
            languages = listOf("zh", "ja"),
            model = 16_534_782L to "da72dc72ca4dc220df0dfde68c1dedc31c58d3e76a25871122e5056227d50092",
            dictionary = 148_345L to "5dfeb2777f6d0db8177d8128a8acfcf6e6276dc4ac73ea3bf0dc06d6a5e85d8e",
        ),
    )

    private fun remote(
        id: String,
        script: Script,
        repo: String,
        commit: String,
        languages: List<String>,
        model: Pair<Long, String>,
        dictionary: Pair<Long, String>,
    ) = LanguagePack(
        id = id,
        script = script,
        languageTags = languages,
        files = listOf(
            PackFile(MODEL_FILE, urls(repo, commit, "inference.onnx"), model.second, model.first),
            PackFile(DICTIONARY_SOURCE_FILE, urls(repo, commit, "inference.yml"), dictionary.second, dictionary.first),
        ),
    )

    private fun urls(repo: String, commit: String, file: String) =
        listOf("$HOST/$repo/resolve/$commit/$file", "$MIRROR/$repo/resolve/$commit/$file")

    /** The recognition model, as installed. */
    const val MODEL_FILE = "rec.onnx"

    /** The file the dictionary is downloaded as; the installer turns it into [DICTIONARY_FILE] and deletes it. */
    const val DICTIONARY_SOURCE_FILE = "dict.yml"

    /** The dictionary, as installed: one character per line. */
    const val DICTIONARY_FILE = "dict.txt"

    /**
     * The languages of the Latin alphabet the bundled recogniser reads (its dictionary has their letters). Vietnamese is not one:
     * its stacked tone marks are not in the dictionary, and the recogniser does not offer it (X7-028), so the catalogue does not either.
     */
    val LATIN_LANGUAGES: List<String> = listOf(
        "en", "de", "fr", "es", "it", "pt", "nl", "sv", "da", "no", "nb", "nn", "fi", "is", "pl", "cs", "sk", "sl",
        "hr", "bs", "sq", "hu", "ro", "tr", "id", "ms", "ca", "gl", "eu", "ga", "cy", "mt", "lt", "lv", "et",
        "af", "sw", "tl", "fil", "la", "eo",
    )
}
