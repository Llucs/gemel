package gemel

import java.net.HttpURLConnection.HTTP_OK

internal class OpenAiModelCatalog(private val backend: GeminiBackend) {
    private val epoch = epochSeconds()

    fun respond(x: AdapterExchange) {
        val list = withMappedUpstream(UpstreamFailure.CATALOG) { backend.listModels() }
        respondHttp(
            x,
            HTTP_OK,
            mapOf(
                "object" to "list",
                "data" to
                    list.map {
                        mapOf(
                            "id" to it.id,
                            "object" to "model",
                            "created" to epoch,
                            "owned_by" to "google",
                            "display" to it.display,
                            "verified" to it.verified,
                            "source" to it.source)
                    }))
    }
}
