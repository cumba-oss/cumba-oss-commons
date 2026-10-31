package net.cumba.datatable.help;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLConnection;
import java.util.zip.GZIPInputStream;

import org.jspecify.annotations.Nullable;

/**
 * Static helpers for {@link URI}s that may point into an archive ({@code jar:file:/x.zip!/y}) or
 * carry a {@code #fragment} naming a member inside a file.
 */
public final class URIHelper
{

    private URIHelper()
    {
        throw new UnsupportedOperationException("utility class");
    }


    /**
     * Returns the last path segment of a URI, without its fragment. For an opaque URI (such as
     * {@code jar:file:/x.jar!/y.cdt}) the scheme-specific part is used as the path.
     *
     * @param aUri
     *            the URI; may be {@code null}.
     * @return the text after the last {@code /}, the whole path if it has no {@code /}, or
     *         {@code null} for a {@code null} URI.
     */
    public static @Nullable String getFileName(@Nullable URI aUri)
    {
        if (aUri == null)
        {
            return null;
        }
        // Opaque URIs (e.g. jar:file:/x.jar!/y.cdt, mailto:…) carry their content in the
        // scheme-specific part, not in the path — getPath() is null for them — so, exactly as
        // replaceFragment does, read getSchemeSpecificPart() instead. That accessor already
        // excludes the fragment, so "jar:file:/x.jar!/y.cdt#TABLE1" behaves like the
        // fragment-free URI here too.
        String path = aUri.isOpaque() ? aUri.getSchemeSpecificPart() : aUri.getPath();
        return CDT.getAfterLast(path, '/');
    }


    /**
     * Converts a {@code file:} URI to a {@link File}, dropping any fragment first.
     *
     * @param aUri
     *            the URI; may be {@code null}.
     * @return the file, or {@code null} if {@code aUri} is {@code null} or its scheme is not
     *         {@code file} (case-insensitive).
     * @throws IllegalArgumentException
     *             if the {@code file:} URI cannot name a local file (see {@link File#File(URI)}),
     *             e.g. it has an authority or a query.
     */
    public static @Nullable File asFile(@Nullable URI aUri)
    {
        if (aUri == null)
        {
            return null;
        }
        if (!"file".equalsIgnoreCase(aUri.getScheme()))
        {
            return null;
        }
        if (!CDT.isEmptyOrNull(aUri.getFragment()))
        {
            return new File(replaceFragment(aUri, null));
        }
        return new File(aUri);
    }


    /**
     * Opens an input stream on {@code aUri} <b>without</b> the JVM-wide jar-file cache — the way
     * every provider opens user data.
     * <p>
     * {@code aUri.toURL().openStream()} on a {@code jar:} URL (a file inside a zip, e.g.
     * {@code jar:file:/study.zip!/dm.json}) goes through {@code JarURLConnection}, which by default
     * keeps the archive open in a cache for the life of the JVM, after the stream is closed.
     * Measured on JDK 25: the archive keeps an open handle, so on Windows it stays locked until the
     * application exits, and on every OS a re-read after the archive is replaced returns the OLD
     * content. With caching off, closing the stream closes the archive. For {@code file:} this is
     * the same stream {@code openStream()} returns; for {@code http(s):} the body is the same, but
     * an uncached request also carries {@code Cache-Control: no-cache} / {@code Pragma: no-cache}
     * and bypasses any installed {@code ResponseCache} (none is installed in this stack). A
     * {@code #fragment} is carried into the URL's ref and ignored by the connection, exactly as
     * before.
     * </p>
     * <p>
     * ⚠ Cost: uncached, each open of a {@code jar:file:} URL re-reads the archive's central
     * directory. The app's own classpath resources do not come through here and keep their cache.
     * </p>
     * <p>
     * Over {@code http(s):} the request asks for {@code Accept-Encoding: gzip}, and a body the
     * server sends with {@code Content-Encoding: gzip} is decoded here: callers always see the
     * decoded bytes, so a downloaded file and its size are the uncompressed ones. A server that
     * ignores the header is read as before. {@code file:} and {@code jar:} are read raw — a
     * {@code .gz} file on disk is not decoded.
     * </p>
     *
     * @param aUri
     *            the location to read.
     * @return a stream the caller must close.
     * @throws IOException
     *             if the location cannot be opened.
     */
    public static InputStream openStream(URI aUri) throws IOException
    {
        URLConnection connection = aUri.toURL().openConnection();
        connection.setUseCaches(false);
        if (connection instanceof HttpURLConnection http)
        {
            http.setRequestProperty("Accept-Encoding", "gzip");
            return decode(http.getInputStream(), http.getContentEncoding());
        }
        return connection.getInputStream();
    }


    /**
     * Visible for tests: decodes a body sent with {@code Content-Encoding: gzip} (matched
     * case-insensitively), and passes any other body through unchanged. If the gzip header is
     * broken, {@code aIn} is closed before the exception propagates, so no connection leaks: the
     * caller owns a stream only once it is returned.
     *
     * @param aIn
     *            the body as received.
     * @param aContentEncoding
     *            the response's {@code Content-Encoding}; {@code null} when there is none.
     * @return the decoded stream, or {@code aIn} itself.
     * @throws IOException
     *             if the gzip header cannot be read.
     */
    static InputStream decode(InputStream aIn, @Nullable String aContentEncoding) throws IOException
    {
        if (!"gzip".equalsIgnoreCase(aContentEncoding))
        {
            return aIn;
        }
        try
        {
            return new GZIPInputStream(aIn, 65_536);
        }
        catch (IOException e)
        {
            try
            {
                aIn.close();
            }
            catch (IOException suppressed)
            {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
    }


    /**
     * Returns a copy of a URI with its fragment replaced or removed; scheme, authority, path and
     * query (or, for an opaque URI, the scheme-specific part) are kept.
     *
     * @param uri
     *            the URI.
     * @param newFragment
     *            the new fragment, unencoded; {@code null} removes the fragment.
     * @return the new URI.
     * @throws IllegalArgumentException
     *             if the components do not form a valid URI.
     */
    public static URI replaceFragment(URI uri, @Nullable String newFragment)
    {
        try
        {
            if (uri.isOpaque())
            {
                // Opaque URIs (e.g. jar:file:/x.jar!/y.cdt, mailto:…) carry their content in the
                // scheme-specific part, not in authority/path/query — getPath() is null — so they
                // require the opaque (scheme, ssp, fragment) constructor.
                return new URI(uri.getScheme(), uri.getSchemeSpecificPart(), newFragment);
            }
            return new URI(uri.getScheme(), uri.getAuthority(), uri.getPath(), uri.getQuery(),
                    newFragment);
        }
        catch (URISyntaxException e)
        {
            throw new IllegalArgumentException("Invalid fragment: " + newFragment, e);
        }
    }
}
