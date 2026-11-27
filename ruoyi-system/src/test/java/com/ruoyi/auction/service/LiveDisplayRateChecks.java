package com.ruoyi.auction.service;
import java.util.*;
import java.time.*;
import java.nio.file.*;
public class LiveDisplayRateChecks {
 public static void main(String[]args)throws Exception {
  Map<String,String>v=new HashMap<>();Instant now=Instant.parse("2026-10-27T12:00:00Z");PayPalConfiguration c=new PayPalConfiguration(v::get,Clock.fixed(now,ZoneOffset.UTC));
  check(!Boolean.TRUE.equals(c.displayRate().get("available")),"Missing quote enabled");v.put("PAYPAL_CNY_TO_USD_RATE","0.14");v.put("PAYPAL_RATE_UPDATED_AT",now.minusSeconds(3600).toString());
  check(Boolean.TRUE.equals(c.displayRate().get("available")),"Fresh quote missing");check(c.displayRate().get("rate").toString().equals("0.14"),"Rate changed");check(!c.ready(),"Display enabled actual payment without credentials");
  v.put("PAYPAL_CLIENT_SECRET","private-test");check(!c.displayRate().toString().contains("private-test"),"Credential leaked");
  v.put("PAYPAL_RATE_UPDATED_AT",now.minusSeconds(86400).toString());check(!Boolean.TRUE.equals(c.displayRate().get("available")),"Stale quote displayed");v.put("PAYPAL_RATE_UPDATED_AT",now.plusSeconds(1).toString());check(!Boolean.TRUE.equals(c.displayRate().get("available")),"Future quote displayed");
  Path file=Files.createTempFile("live-display-rate-", ".properties");try{v.put("PAYPAL_RATE_FILE",file.toString());v.put("PAYPAL_RATE_UPDATED_AT",now.toString());Files.writeString(file,"corrupt");check(!Boolean.TRUE.equals(c.displayRate().get("available")),"Invalid file fell back to environment");Files.writeString(file,"PAYPAL_CNY_TO_USD_RATE=0.13\nPAYPAL_RATE_UPDATED_AT="+now.minusSeconds(3600)+"\nPAYPAL_RATE_CHECKED_AT="+now);check(c.displayRate().get("rate").toString().equals("0.13"),"File snapshot ignored");}finally{Files.deleteIfExists(file);}
  System.out.println("PASS: indicative USD quote freshness, stale/future/invalid-file fallback, no payment enablement or secret exposure");
 }
 static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
}
