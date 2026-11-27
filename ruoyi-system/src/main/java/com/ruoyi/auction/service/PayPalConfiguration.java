package com.ruoyi.auction.service;

import java.math.BigDecimal;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** Fail-closed PayPal configuration. Exchange rates are explicit merchant quotes, never guessed. */
@Component
public class PayPalConfiguration
{
    private final Function<String, String> values;
    private final Clock clock;

    @Autowired
    public PayPalConfiguration(Environment environment)
    {
        this(environment::getProperty, Clock.systemUTC());
    }

    PayPalConfiguration(Function<String, String> values, Clock clock)
    {
        this.values = values;
        this.clock = clock;
    }

    public boolean enabled() { return flag("PAYPAL_ENABLED"); }
    /** Company is the PayPal payee; the existing order ledger settles each store in CNY. */
    public boolean companyCollection() { return flag("PAYPAL_COMPANY_COLLECTION_ENABLED"); }
    public String environment() { return value("PAYPAL_ENVIRONMENT", "sandbox"); }
    public String currency() { return value("PAYPAL_CURRENCY", "USD"); }
    public String clientId() { return value("PAYPAL_CLIENT_ID", ""); }
    String clientSecret() { return value("PAYPAL_CLIENT_SECRET", ""); }
    public String merchantId() { return value("PAYPAL_MERCHANT_ID", ""); }
    public String webhookId() { return value("PAYPAL_WEBHOOK_ID", ""); }
    public String returnUrl() { return httpsUrl("PAYPAL_RETURN_URL"); }
    public String cancelUrl() { return httpsUrl("PAYPAL_CANCEL_URL"); }

    /** Historical payment reconciliation and refunds must survive disabling new checkout. */
    public boolean credentialsReady()
    {
        return ("sandbox".equals(environment()) || "live".equals(environment()))
                && credential(clientId()) && credential(clientSecret())
                && merchantId().matches("[A-Za-z0-9]{5,40}")
                && webhookId().matches("[A-Za-z0-9-]{5,100}");
    }

    public boolean ready()
    {
        return enabled() && credentialsReady() && "USD".equals(currency()) && rateFresh()
                && quoteTtlSeconds() >= 30;
    }

    public void requireReady()
    {
        if (!ready()) throw new IllegalStateException("海外支付暂不可用，请选择其他付款方式");
    }

    public BigDecimal rate()
    {
        ExchangeRate quote = exchangeRate();
        return quote == null ? null : quote.rate;
    }

    public Instant rateUpdatedAt()
    {
        ExchangeRate quote = exchangeRate();
        return quote == null ? null : quote.updatedAt;
    }

    public boolean rateFresh()
    {
        return rateFresh(exchangeRate());
    }

    /** Public indicative display, using the same immutable snapshot and freshness policy as checkout. */
    public java.util.Map<String,Object> displayRate() {
        ExchangeRate snapshot=exchangeRate();java.util.Map<String,Object> result=new java.util.LinkedHashMap<>();
        boolean valid=rateFresh(snapshot);result.put("available",valid);result.put("base","CNY");result.put("currency","USD");result.put("serverNow",clock.millis());
        if(valid){result.put("rate",snapshot.rate);result.put("updatedAt",snapshot.updatedAt.toEpochMilli());
            long expires=snapshot.updatedAt.plusSeconds(boundedLong("PAYPAL_RATE_MAX_AGE_HOURS",24,1,168)*3600).toEpochMilli();
            if(snapshot.checkedAt!=null)expires=Math.min(expires,snapshot.checkedAt.plusSeconds(86400).toEpochMilli());result.put("expiresAt",expires);}
        return result;
    }

    /** One immutable snapshot keeps amount and reference date paired during daily refreshes. */
    static final class ExchangeRate
    {
        final BigDecimal rate;
        final Instant updatedAt;
        final Instant checkedAt;
        ExchangeRate(BigDecimal rate, Instant updatedAt, Instant checkedAt)
        {
            this.rate = rate;
            this.updatedAt = updatedAt;
            this.checkedAt = checkedAt;
        }
    }

    ExchangeRate exchangeRate()
    {
        try
        {
            String path = value("PAYPAL_RATE_FILE", "");
            String raw = value("PAYPAL_CNY_TO_USD_RATE", "");
            String updated = value("PAYPAL_RATE_UPDATED_AT", "");
            Instant checked = null;
            if (!path.isEmpty())
            {
                Path file = Paths.get(path);
                if (!file.isAbsolute() || Files.size(file) > 4096) return null;
                Properties rate = new Properties();
                try (InputStream input = Files.newInputStream(file)) { rate.load(input); }
                raw = rate.getProperty("PAYPAL_CNY_TO_USD_RATE", "").trim();
                updated = rate.getProperty("PAYPAL_RATE_UPDATED_AT", "").trim();
                checked = Instant.parse(rate.getProperty("PAYPAL_RATE_CHECKED_AT", "").trim());
            }
            if (!raw.matches("[0-9]{1,10}(\\.[0-9]{1,12})?")) return null;
            BigDecimal rate = new BigDecimal(raw);
            return rate.signum() > 0 ? new ExchangeRate(rate, Instant.parse(updated), checked) : null;
        }
        // A configured file failing validation must never fall back to an old environment quote.
        catch (Exception ignored) { return null; }
    }

    boolean rateFresh(ExchangeRate quote)
    {
        long hours = boundedLong("PAYPAL_RATE_MAX_AGE_HOURS", 24, 1, 168);
        if (quote == null || hours < 1) return false;
        Instant now = clock.instant();
        if (quote.checkedAt != null && (quote.checkedAt.isAfter(now)
                || quote.checkedAt.isBefore(quote.updatedAt)
                || Duration.between(quote.checkedAt, now).compareTo(Duration.ofHours(24)) >= 0)) return false;
        return !quote.updatedAt.isAfter(now)
                && Duration.between(quote.updatedAt, now).compareTo(Duration.ofHours(hours)) < 0;
    }

    public long quoteTtlSeconds() { return boundedLong("PAYPAL_QUOTE_TTL_SECONDS", 600, 30, 3600); }
    public boolean cardEnabled() { return ready() && flag("PAYPAL_CARD_ENABLED"); }
    public boolean applePayEnabled() { return ready() && flag("PAYPAL_APPLE_PAY_ENABLED"); }
    public boolean googlePayEnabled() { return ready() && flag("PAYPAL_GOOGLE_PAY_ENABLED"); }

    public Map<String, Object> publicConfig()
    {
        boolean ready = ready();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("enabled", enabled());
        result.put("ready", ready);
        result.put("officialOnly", !companyCollection());
        result.put("collectionMode", companyCollection() ? "company" : "official");
        result.put("environment", "live".equals(environment()) ? "live" : "sandbox");
        result.put("currency", "USD");
        result.put("cardEnabled", cardEnabled());
        result.put("applePayEnabled", applePayEnabled());
        result.put("googlePayEnabled", googlePayEnabled());
        result.put("message", ready ? "按页面显示的美元金额付款" : "海外支付暂不可用，请选择其他付款方式");
        if (ready) result.put("clientId", clientId());
        return result;
    }

    /** Only for an owned, validated, already-created fixed-amount provider order. */
    public Map<String, Object> recoveryConfig()
    {
        Map<String, Object> result = new LinkedHashMap<>(publicConfig());
        boolean ready = enabled() && credentialsReady() && "USD".equals(currency());
        result.put("ready", ready);
        result.put("cardEnabled", ready && flag("PAYPAL_CARD_ENABLED"));
        result.put("applePayEnabled", ready && flag("PAYPAL_APPLE_PAY_ENABLED"));
        result.put("googlePayEnabled", ready && flag("PAYPAL_GOOGLE_PAY_ENABLED"));
        if (ready) result.put("clientId", clientId()); else result.remove("clientId");
        return result;
    }

    String apiBase()
    {
        if ("sandbox".equals(environment())) return "https://api-m.sandbox.paypal.com";
        if ("live".equals(environment())) return "https://api-m.paypal.com";
        throw new IllegalStateException("海外支付配置不可用");
    }

    private boolean flag(String name) { return "true".equalsIgnoreCase(value(name, "false")); }

    private String value(String name, String fallback)
    {
        String value = values.apply(name);
        return value == null || value.trim().isEmpty() ? fallback : value.trim();
    }

    private long boundedLong(String name, long fallback, long min, long max)
    {
        try
        {
            long value = Long.parseLong(value(name, Long.toString(fallback)));
            return value >= min && value <= max ? value : -1;
        }
        catch (RuntimeException ignored) { return -1; }
    }

    private boolean credential(String value)
    {
        return value.length() >= 8 && value.length() <= 1024 && value.matches("[\\x21-\\x7E]+");
    }

    private String httpsUrl(String name)
    {
        String value = value(name, "");
        if (value.isEmpty()) return "";
        try
        {
            URI uri = new URI(value);
            if ("https".equals(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null
                    && uri.getFragment() == null && (uri.getPort() == -1 || uri.getPort() == 443)) return value;
        }
        catch (Exception ignored) { }
        return "";
    }
}
