package com.pg85.otg.util.helpers;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

public class StreamHelper
{
    private static final int SCRATCH_SIZE = 4096;
    private static final ThreadLocal<byte[]> READ_SCRATCH = ThreadLocal.withInitial(() -> new byte[SCRATCH_SIZE]);

    public static void writeStringToStream(DataOutput out, String value) throws IOException
    {
        boolean isNull;
        out.writeBoolean(isNull = value == null);
        if(!isNull)
        {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            out.writeShort(bytes.length);
            out.write(bytes);
        }
    }

    public static String readStringFromStream(DataInput in) throws IOException
    {
        if(in.readBoolean())
        {
            return null;
        }
        int len = in.readShort() & 0xFFFF;
        if(len == 0)
        {
            return "";
        }
        if(len <= SCRATCH_SIZE)
        {
            byte[] buf = READ_SCRATCH.get();
            in.readFully(buf, 0, len);
            return new String(buf, 0, len, StandardCharsets.UTF_8);
        }
        byte[] bytes = new byte[len];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
