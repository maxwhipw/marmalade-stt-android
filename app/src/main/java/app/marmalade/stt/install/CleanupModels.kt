package app.marmalade.stt.install

/**
 * A voice-cleanup model (#192): downloaded, verified and installed like an engine's files
 * ([ModelInstaller], D5), but no engine: the capture path runs it on the mic audio.
 *
 * @property licenseKey its [app.marmalade.stt.data.LicenseCatalog] component key.
 */
data class CleanupModel(
    override val id: String,
    override val files: List<ModelFile>,
    val licenseKey: String,
) : ModelDownload {
    override val previousFiles: List<ModelFile> get() = emptyList()

    fun file(role: FileRole): ModelFile = files.first { it.role == role }
}

/**
 * The voice-cleanup pack (#192): DeepFilterNet3 for "Reduce background noise" (#169), x7-longcall for voice
 * isolation (#188) and CAM++ for voice enrolment's owner check (#189). One install each, so a language that gets
 * noise reduction but not isolation can fetch DF3 alone; together about 71 MB.
 *
 * Release assets of our engines repo, as every engine's (D5: no download from Hugging Face), all under one tag,
 * [TAG], named `<id>-<name>` there and installed as `<name>`. **[TAG] isn't published yet** (it needs Max's yes, as
 * every upload): its URLs answer 404 until it is. They wait in `tools/release/pack-urls.txt`, outside the release gate
 * (`check-engine-urls.sh`), because no release build can request the pack yet.
 * DF3 is our own export (`tools/df3-export`); x7 and CAM++ are third-party files re-hosted byte for byte from the
 * sources NOTICE.md names (x7: Hugging Face `YamiSukkehirho/voxlock-distill` at `5fe7d0f2`; CAM++: sherpa-onnx's
 * `speaker-recongition-models` GitHub release).
 *
 * Nothing downloads them unless something asks ([app.marmalade.stt.speech.CleanupPack.download]); in release builds
 * nothing does yet: the isolation and enrolment screens aren't shipped. SttEngineCatalogTest pins their lines in
 * `tools/release/pack-urls.txt`, and keeps them out of `engine-urls.txt` until a release can request the pack.
 */
object CleanupModels {
    /** The engines-repo release that holds the pack (the next free tag after v17, when it was picked). */
    const val TAG = "v18"

    const val NOISE_REDUCTION = "deepfilternet3-stream"
    const val VOICE_ISOLATION = "voxlock-x7-longcall"
    const val SPEAKER_CHECK = "campplus-voxceleb"

    private const val BASE = "https://github.com/maxwhipw/marmalade-stt-engines/releases/download/$TAG"

    private fun asset(role: FileRole, id: String, name: String, sha256: String, size: Long) =
        ModelFile(role, name, "$BASE/$id-$name", sha256, size)

    /** The pack, in download order: DF3 first (the others run only beside it), then x7, then CAM++. */
    val all: List<CleanupModel> = listOf(
        CleanupModel(
            id = NOISE_REDUCTION,
            licenseKey = "deepfilternet3",
            files = listOf(
                asset(FileRole.DENOISER, NOISE_REDUCTION, "df3_stream.onnx", "e3badf556db6b7c646a9549fb6d55b9c083a00da8068eb186b9e8d20d17822c8", 8_784_321L),
            ),
        ),
        CleanupModel(
            id = VOICE_ISOLATION,
            licenseKey = "voxlock-x7-longcall",
            // VoiceIsolation reads them from one folder under exactly these names.
            files = listOf(
                asset(FileRole.ISOLATION_ENROL, VOICE_ISOLATION, "enroll.onnx", "88b7ed5f9d85a525dfb22f439d31421cc36e9e0a72074f8a07671bb22814ca77", 16_722_476L),
                asset(FileRole.ISOLATION_CHUNK, VOICE_ISOLATION, "chunk_int8.onnx", "16c5082074588407a846636d78a85fee0d0f3b45fdaabd6dd59f2b5bdf5b9779", 15_672_847L),
            ),
        ),
        CleanupModel(
            id = SPEAKER_CHECK,
            licenseKey = "3dspeaker-campplus-voxceleb",
            files = listOf(
                asset(FileRole.SPEAKER_EMBEDDING, SPEAKER_CHECK, "3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx", "98daf9bcf1c8abf3db374fec4c27a5eda7c58705bb3f180d057b085a72a88bb5", 29_596_979L),
            ),
        ),
    )

    fun byId(id: String): CleanupModel? = all.firstOrNull { it.id == id }
}
