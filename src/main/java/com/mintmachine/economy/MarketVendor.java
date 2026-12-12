package com.mintmachine.economy;

import java.util.List;

/**
 * One market vendor, as set in the market section of settings.json.
 *
 * @param id          short name, also the language key suffix (vendor.mintmachine_economy.&lt;id&gt;)
 * @param name        shown when the language file has no name for the vendor
 * @param icon        item shown on the vendor's tab
 * @param villager    the villager profession that sells this vendor's goods (engineer, technician, grocer, arcanist)
 * @param mods        mod ids whose items this vendor sells; * at the end (or start) matches any id starting (or
 *                    ending) with the rest
 * @param excludeMods mod ids left out even when mods matches them
 * @param vanillaTags item tags (without #) whose minecraft: items this vendor also sells
 */
public record MarketVendor(String id, String name, String icon, String villager, List<String> mods,
        List<String> excludeMods, List<String> vanillaTags) {

    /** Whether this vendor sells items of the given mod id (namespace). */
    public boolean sellsMod(String namespace) {
        if (excludeMods.contains(namespace)) {
            return false;
        }
        for (String pattern : mods) {
            boolean match;
            if (pattern.length() > 1 && pattern.endsWith("*")) {
                match = namespace.startsWith(pattern.substring(0, pattern.length() - 1));
            } else if (pattern.length() > 1 && pattern.startsWith("*")) {
                match = namespace.endsWith(pattern.substring(1));
            } else {
                match = namespace.equals(pattern);
            }
            if (match) {
                return true;
            }
        }
        return false;
    }
}
