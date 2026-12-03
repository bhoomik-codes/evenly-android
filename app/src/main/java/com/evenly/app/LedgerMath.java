package com.evenly.app;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.Currency;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Ledger arithmetic in exact integer minor units, matching the Evenly web app. */
public final class LedgerMath {
    public static final long MAX_MINOR = 999_999_999_999L;
    private LedgerMath() {}

    public static int scale(String currency) {
        return Math.max(Currency.getInstance(currency).getDefaultFractionDigits(), 0);
    }

    public static long parseMinor(String raw, String currency) {
        String text = raw.trim();
        if (!text.matches("[0-9]{1,13}(\\.[0-9]{1,3})?"))
            throw new IllegalArgumentException("Enter a valid amount without commas.");
        int fraction = text.indexOf('.');
        int places = scale(currency);
        if (fraction >= 0 && text.length() - fraction - 1 > places)
            throw new IllegalArgumentException("Use at most " + places + " decimal places for " + currency + ".");
        try {
            long amount = new BigDecimal(text).movePointRight(places).longValueExact();
            if (amount > MAX_MINOR) throw new ArithmeticException();
            return amount;
        } catch (ArithmeticException ignored) {
            throw new IllegalArgumentException("This amount is too large.");
        }
    }

    public static Map<String, Long> equalSplit(long amount, List<String> participants) {
        if (amount <= 0L || amount > MAX_MINOR)
            throw new IllegalArgumentException("Enter a valid positive expense amount.");
        if (participants.isEmpty()) throw new IllegalArgumentException("Choose at least one member.");
        long base = amount / participants.size();
        long remainder = amount % participants.size();
        Map<String, Long> shares = new LinkedHashMap<>();
        for (int i = 0; i < participants.size(); i++) {
            String id = participants.get(i);
            if (id == null || id.isEmpty() || shares.containsKey(id))
                throw new IllegalArgumentException("Choose each member only once.");
            shares.put(id, base + (i < remainder ? 1L : 0L));
        }
        return shares;
    }

    public static Map<String, Long> balances(JSONArray members, JSONArray entries) throws JSONException {
        Map<String, Long> net = new LinkedHashMap<>();
        for (int i = 0; i < members.length(); i++) net.put(members.getJSONObject(i).getString("id"), 0L);
        for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.getJSONObject(i);
            long amount = entry.getLong("amount");
            add(net, entry.getString("payer"), amount);
            if ("settlement".equals(entry.getString("kind"))) {
                add(net, entry.getString("recipient"), -amount);
            } else {
                JSONObject shares = entry.getJSONObject("shares");
                for (Iterator<String> names = shares.keys(); names.hasNext();) {
                    String member = names.next();
                    add(net, member, -shares.getLong(member));
                }
            }
        }
        return net;
    }

    private static void add(Map<String, Long> net, String member, long delta) {
        long previous = net.getOrDefault(member, 0L);
        net.put(member, Math.addExact(previous, delta));
    }

    public static String money(long amount, String currency) {
        NumberFormat formatter = NumberFormat.getCurrencyInstance(
            "INR".equals(currency) ? Locale.forLanguageTag("en-IN") : Locale.US);
        formatter.setCurrency(Currency.getInstance(currency));
        int places = scale(currency);
        formatter.setMinimumFractionDigits(places);
        formatter.setMaximumFractionDigits(places);
        return formatter.format(BigDecimal.valueOf(amount, places));
    }
}
