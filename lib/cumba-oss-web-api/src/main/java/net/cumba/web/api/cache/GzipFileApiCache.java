package net.cumba.web.api.cache;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import lombok.NonNull;
import org.jspecify.annotations.Nullable;

/**
 * File-system based {@link ApiCache} implementation that stores cache files gzip-compressed. This
 * reduces disk usage for large API responses at the cost of a small CPU overhead for
 * compression/decompression.
 *
 * <p>
 * Uses the same file naming convention as {@link FileApiCache} but appends {@code .gz} to the file
 * extension (e.g., {@code .json.gz}).
 * </p>
 *
 * <p>
 * Metadata sidecar files ({@code .meta}) are stored uncompressed since they are small.
 * </p>
 */
public class GzipFileApiCache extends FileApiCache
{

    /**
     * Creates a gzip-compressed file cache with the given directory and file extension.
     *
     * @param aCacheDir
     *            the directory to store cache files in.
     * @param aExtension
     *            the base file extension including the dot (e.g., ".json", ".xml"). The actual
     *            files will have {@code .gz} appended (e.g., ".json.gz").
     */
    public GzipFileApiCache(@NonNull Path aCacheDir, @NonNull String aExtension)
    {
        super(aCacheDir, aExtension + ".gz");
    }


    /**
     * Creates a gzip-compressed file cache with the given directory, file extension, and optional
     * validator.
     *
     * @param aCacheDir
     *            the directory to store cache files in.
     * @param aExtension
     *            the base file extension including the dot (e.g., ".json", ".xml"). The actual
     *            files will have {@code .gz} appended (e.g., ".json.gz").
     * @param aValidator
     *            an optional {@link CacheValidator} consulted before serving cached entries.
     */
    public GzipFileApiCache(@NonNull Path aCacheDir, @NonNull String aExtension,
            @Nullable CacheValidator aValidator)
    {
        super(aCacheDir, aExtension + ".gz", aValidator);
    }


    @Override
    protected Optional<byte[]> readCacheFile(Path aCacheFile) throws IOException
    {
        try (InputStream fis = openRawCacheFile(aCacheFile);
                GZIPInputStream gis = new GZIPInputStream(fis))
        {
            return Optional.of(gis.readAllBytes());
        }
    }


    @Override
    protected InputStream openCacheFileStream(Path aCacheFile) throws IOException
    {
        InputStream fis = openRawCacheFile(aCacheFile);
        try
        {
            return new GZIPInputStream(fis);
        }
        catch (IOException aFailure)
        {
            // The GZIPInputStream constructor reads and validates the header, so it can fail after
            // the file handle is open. Nothing else will ever see that handle, so close it here or
            // it leaks for the lifetime of the JVM.
            try
            {
                fis.close();
            }
            catch (IOException aCloseFailure)
            {
                aFailure.addSuppressed(aCloseFailure);
            }
            throw aFailure;
        }
    }


    /**
     * Opens the stored, still compressed bytes of a cache file; both readers of this class open the
     * file here. The default is {@link Files#newInputStream}; a subclass may supply another stream
     * (a test, one whose {@code close()} fails).
     *
     * @param aCacheFile
     *            the cache file
     * @return the raw stream, owned by the caller
     * @throws IOException
     *             if the file cannot be opened
     */
    protected InputStream openRawCacheFile(Path aCacheFile) throws IOException
    {
        return Files.newInputStream(aCacheFile);
    }


    @SuppressWarnings("PMD.EmptyCatchBlock")
    @Override
    public void write(String aPath, byte[] aContent)
    {
        Path tmp = null;
        try
        {
            Path cacheFile = cacheDir().resolve(toCacheFileName(aPath));
            Files.createDirectories(cacheFile.getParent());

            tmp = Files.createTempFile(cacheDir(), "cache", ".tmp.gz");
            try (OutputStream fos = Files.newOutputStream(tmp);
                    GZIPOutputStream gos = new GZIPOutputStream(fos))
            {
                gos.write(aContent);
            }
            Files.move(tmp, cacheFile, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            tmp = null;
        }
        catch (IOException _)
        {
            // Cache write failures are non-fatal
        }
        finally
        {
            if (tmp != null)
            {
                try
                {
                    Files.deleteIfExists(tmp);
                }
                catch (IOException _)
                {
                    // Best-effort cleanup
                }
            }
        }
    }
}
