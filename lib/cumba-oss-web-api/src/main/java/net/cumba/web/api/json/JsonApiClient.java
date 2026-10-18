package net.cumba.web.api.json;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import net.cumba.web.api.AbstractApiClient;
import net.cumba.web.api.ApiException;
import net.cumba.web.api.ApiResource;
import net.cumba.web.api.http.HttpRequest;
import net.cumba.web.api.http.HttpResponse;
import org.jspecify.annotations.Nullable;

/**
 * JSON API client that extends {@link AbstractApiClient} with JSON-specific parsing via Jackson.
 *
 * <p>
 * Handles JSON parsing and wraps responses as {@link ApiResource} views backed by
 * {@link JsonNodeResource}. All transport, caching, and header management is handled by the
 * abstract base class.
 * </p>
 *
 * <p>
 * Usage:
 *
 * <pre>
 *
 * JsonApiClient client = JsonApiClient.builder().transport(new JdkHttpTransport())
 *         .baseUrl("https://api.example.com").defaultHeader("Accept", "application/json")
 *         .cacheDir(Path.of("cache")).build();
 *
 * AdamProduct product = client.get("/mdr/adam/adam-2-1", AdamProduct.class);
 * </pre>
 */
public class JsonApiClient extends AbstractApiClient
{

    private final ObjectMapper objectMapper;

    protected JsonApiClient(Builder builder)
    {
        super(builder, ".json");
        this.objectMapper = builder.objectMapper != null ? builder.objectMapper
                : new ObjectMapper();
    }

    // --- Public API ---


    /**
     * Performs a GET request and returns the response as a typed {@link ApiResource}.
     *
     * @param aPath
     *            the path relative to the base URL (e.g. "/mdr/adam/adam-2-1")
     * @param aType
     *            the target ApiResource interface
     * @param <T>
     *            the target type
     * @return the parsed resource
     * @throws ApiException
     *             if the server returns a non-2xx status
     * @throws IOException
     *             if an I/O error occurs
     */
    public <T extends ApiResource> T get(String aPath, Class<T> aType) throws IOException
    {
        JsonNode node = getRawJson(aPath);
        return JsonNodeResource.of(node, aType);
    }


    /**
     * Performs a GET request and returns the response as a plain {@link ApiResource}.
     */
    public ApiResource get(String aPath) throws IOException
    {
        JsonNode node = getRawJson(aPath);
        return JsonNodeResource.of(node);
    }


    /**
     * Performs a GET request and returns the raw {@link JsonNode}. If caching is enabled, serves
     * from cache when available and writes new responses to the cache.
     */
    public JsonNode getRawJson(String aPath) throws IOException
    {
        HttpRequest request = newGetRequest(aPath);
        try (HttpResponse response = execute(request, true))
        {
            if (!response.isSuccess())
            {
                String body = readBodySafe(response);
                throw new ApiException(response.statusCode(), body);
            }
            // Read body() ONCE into a local: null-checking one call and dereferencing
            // a second is what SpotBugs 4.10 flags as
            // NP_NULL_ON_SOME_PATH_FROM_RETURN_VALUE.
            // Owned by response, whose try-with-resources closes it.
            @SuppressWarnings("PMD.CloseResource")
            InputStream body = response.body();
            if (body == null)
            {
                throw new ApiException(response.statusCode(),
                        "Server returned empty response body");
            }
            // A 2xx whose body carries no JSON at all - zero bytes, or nothing but
            // whitespace - parses to MissingNode rather than failing, and every
            // accessor on the resulting resource then returns empty with no
            // exception. Fail here instead, symmetrically with the null body above
            // and with a distinct message so the two are diagnosable apart.
            JsonNode node = objectMapper.readTree(body);
            if (node == null || node.isMissingNode())
            {
                throw new ApiException(response.statusCode(),
                        "Server returned a blank response body");
            }
            return node;
        }
    }


    /**
     * Returns the ObjectMapper used for JSON parsing.
     */
    public ObjectMapper objectMapper()
    {
        return objectMapper;
    }

    // --- Builder ---


    /**
     * Starts building a JSON client. {@code transport} and {@code baseUrl} are required.
     *
     * @return a new builder.
     */
    public static Builder builder()
    {
        return new Builder()
        {

            @Override
            public JsonApiClient build()
            {
                return new JsonApiClient(this);
            }
        };
    }

    /**
     * Builder of a {@link JsonApiClient}; obtain one from {@link JsonApiClient#builder()}.
     */
    public abstract static class Builder extends AbstractBuilder<Builder>
    {

        protected @Nullable ObjectMapper objectMapper;

        protected Builder()
        {
            // protected so only JsonApiClient.builder() and subclasses create it; fields start at
            // their defaults
        }


        /**
         * Sets the mapper that parses the responses.
         *
         * @param aObjectMapper
         *            the mapper; {@code null} (the default) means a new default
         *            {@link ObjectMapper}.
         * @return this builder.
         */
        public Builder objectMapper(ObjectMapper aObjectMapper)
        {
            this.objectMapper = aObjectMapper;
            return self();
        }


        /**
         * Creates the client.
         *
         * @return the new client.
         * @throws NullPointerException
         *             if no transport or base URL is set.
         */
        public abstract JsonApiClient build();
    }
}
