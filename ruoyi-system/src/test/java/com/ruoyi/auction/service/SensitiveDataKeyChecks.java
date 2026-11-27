package com.ruoyi.auction.service;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Base64;
import com.ruoyi.common.exception.ServiceException;

/** Runs in separate JVMs so a missing environment key is genuinely exercised. */
public final class SensitiveDataKeyChecks {
    public static void main(String[] args) throws Exception {
        Method encrypt = AuctionAppService.class.getDeclaredMethod("encryptSensitive", String.class);
        encrypt.setAccessible(true);
        if (System.getenv("AUCTION_DATA_KEY") == null) {
            try {
                encrypt.invoke(null, "qa-only-bank-account");
                throw new AssertionError("Missing data key must never use a fixed fallback");
            } catch (InvocationTargetException e) {
                if (!(e.getCause() instanceof ServiceException)
                        || !e.getCause().getMessage().contains("尚未配置")) throw e;
            }
            System.out.println("PASS: missing sensitive-data key fails closed");
        } else {
            String first = (String) encrypt.invoke(null, "qa-only-bank-account");
            String second = (String) encrypt.invoke(null, "qa-only-bank-account");
            if (first.equals(second) || Base64.getDecoder().decode(first).length <= 28)
                throw new AssertionError("Configured encryption must use a fresh nonce");
            System.out.println("PASS: configured sensitive-data key encrypts with independent nonces");
        }
    }
}
