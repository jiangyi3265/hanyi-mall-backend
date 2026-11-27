package com.ruoyi.auction.service;

import java.nio.charset.StandardCharsets;
import com.ruoyi.common.utils.file.FileUploadUtils;

/** 可直接执行的上传文件头安全回归。 */
public final class UploadSignatureChecks
{
    private UploadSignatureChecks()
    {
    }

    public static void main(String[] args)
    {
        check(FileUploadUtils.hasAllowedImageSignature(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)), "PNG");
        check(FileUploadUtils.hasAllowedImageSignature(bytes(0xFF, 0xD8, 0xFF, 0xE0)), "JPEG");
        check(FileUploadUtils.hasAllowedImageSignature("GIF89a".getBytes(StandardCharsets.US_ASCII)), "GIF");
        check(FileUploadUtils.hasAllowedImageSignature("BMdemo".getBytes(StandardCharsets.US_ASCII)), "BMP");
        check(FileUploadUtils.hasAllowedImageSignature("RIFF0000WEBP".getBytes(StandardCharsets.US_ASCII)), "WEBP");
        check(!FileUploadUtils.hasAllowedImageSignature("<script>".getBytes(StandardCharsets.UTF_8)), "伪图片");

        check(FileUploadUtils.hasAllowedVideoSignature(bytes(0, 0, 0, 24, 'f', 't', 'y', 'p')), "MP4/MOV");
        check(FileUploadUtils.hasAllowedVideoSignature(bytes(0x1A, 0x45, 0xDF, 0xA3)), "WEBM");
        check(FileUploadUtils.hasAllowedVideoSignature("RIFF0000AVI ".getBytes(StandardCharsets.US_ASCII)), "AVI");
        check(FileUploadUtils.hasAllowedVideoSignature(".RMFdemo".getBytes(StandardCharsets.US_ASCII)), "RMVB");
        check(!FileUploadUtils.hasAllowedVideoSignature("not-video".getBytes(StandardCharsets.UTF_8)), "伪视频");
        System.out.println("上传安全回归通过：图片/视频真实文件头可识别，伪装扩展名内容会被拒绝");
    }

    private static byte[] bytes(int... values)
    {
        byte[] result = new byte[values.length];
        for (int i = 0; i < values.length; i++)
        {
            result[i] = (byte) values[i];
        }
        return result;
    }

    private static void check(boolean condition, String label)
    {
        if (!condition)
        {
            throw new AssertionError(label + " 文件头校验失败");
        }
    }
}
