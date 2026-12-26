package com.pg85.otg.util;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

public class CompressionUtils
{
    private static final int IO_BUFFER_SIZE = 65536;

    public static InputStream newInflaterInputStream(Path file) throws IOException
    {
        InputStream raw = new BufferedInputStream(Files.newInputStream(file), IO_BUFFER_SIZE);
        try
        {
            return new InflaterInputStream(raw, new Inflater(), IO_BUFFER_SIZE);
        }
        catch(Throwable t)
        {
            raw.close();
            throw t;
        }
    }

    public static OutputStream newDeflaterOutputStream(Path file) throws IOException
    {
        return new DeflaterOutputStream(Files.newOutputStream(file));
    }

    public static InputStream newGZIPInputStream(Path file) throws IOException
    {
        BufferedInputStream bis = new BufferedInputStream(Files.newInputStream(file), IO_BUFFER_SIZE);
        try
        {
            bis.mark(2);
            int b0 = bis.read();
            int b1 = bis.read();
            if(b0 < 0 || b1 < 0)
            {
                throw new EOFException();
            }
            bis.reset();
            int magic = (b0 & 0xFF) | ((b1 & 0xFF) << 8);
            return magic == GZIPInputStream.GZIP_MAGIC ? new GZIPInputStream(bis, IO_BUFFER_SIZE) : bis;
        }
        catch(Throwable t)
        {
            bis.close();
            throw t;
        }
    }

    public static OutputStream newGZIPOutputStream(Path file) throws IOException
    {
        return new GZIPOutputStream(Files.newOutputStream(file));
    }
}
