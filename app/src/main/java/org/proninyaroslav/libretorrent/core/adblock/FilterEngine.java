/*
 * Copyright (C) 2026 ZeroTor contributors
 *
 * This file is part of ZeroTor, a fork of LibreTorrent.
 *
 * ZeroTor is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.core.adblock;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import okhttp3.HttpUrl;

/**
 * Decides what to block by filter lists in the syntax of Adblock Plus, such as EasyList.
 * Immutable once loaded, so it can be used from any thread.
 */
public class FilterEngine {
    public static final int SCRIPT = 1;
    public static final int IMAGE = 1 << 1;
    public static final int STYLESHEET = 1 << 2;
    public static final int XHR = 1 << 3;
    public static final int SUBDOCUMENT = 1 << 4;
    public static final int MEDIA = 1 << 5;
    public static final int FONT = 1 << 6;
    public static final int OTHER = 1 << 7;
    /** A page in a new window. Only blocked by filters that ask for it. */
    public static final int POPUP = 1 << 8;
    /** The page itself. Only blocked by filters that ask for it. */
    public static final int DOCUMENT = 1 << 9;
    private static final int GENERIC_HIDE = 1 << 10;
    private static final int ELEM_HIDE = 1 << 11;
    /** What a filter without type options applies to. */
    private static final int ANY_REQUEST = SCRIPT | IMAGE | STYLESHEET | XHR | SUBDOCUMENT | MEDIA | FONT | OTHER;

    private static final Map<String, Integer> TYPES = Map.ofEntries(
            Map.entry("script", SCRIPT), Map.entry("image", IMAGE), Map.entry("stylesheet", STYLESHEET),
            Map.entry("css", STYLESHEET), Map.entry("xmlhttprequest", XHR), Map.entry("xhr", XHR),
            Map.entry("subdocument", SUBDOCUMENT), Map.entry("frame", SUBDOCUMENT), Map.entry("media", MEDIA),
            Map.entry("font", FONT), Map.entry("other", OTHER), Map.entry("object", OTHER),
            Map.entry("ping", OTHER), Map.entry("websocket", OTHER), Map.entry("webrtc", OTHER),
            Map.entry("popup", POPUP), Map.entry("document", DOCUMENT), Map.entry("doc", DOCUMENT),
            Map.entry("generichide", GENERIC_HIDE), Map.entry("ghide", GENERIC_HIDE),
            Map.entry("elemhide", ELEM_HIDE), Map.entry("ehide", ELEM_HIDE));
    /** Selectors that need more than a style sheet. */
    private static final Pattern PROCEDURAL = Pattern.compile(
            ":-abp-|:has-text|:matches-|:upward|:xpath|:style\\(|:remove|:nth-ancestor|:min-text-length|:watch-attr"
                    + "|:others|\\+js\\(|\\{");
    private static final Set<String> POOR_TOKENS = Set.of("http", "https", "www", "com", "net", "org", "js", "html");

    private static final class Filter {
        String pattern;
        Pattern regex;
        boolean hostAnchor;
        boolean startAnchor;
        boolean endAnchor;
        boolean matchCase;
        int types = ANY_REQUEST;
        /** 1: only third-party requests, -1: only first-party ones. */
        int party;
        String[] domains;
        String[] notDomains;

        boolean applies(String url, String lower, int hostStart, int hostEnd, int type, boolean thirdParty,
                        String pageHost) {
            return (types & type) != 0
                    && (party == 0 || party > 0 == thirdParty)
                    && (domains == null || contains(domains, pageHost))
                    && (notDomains == null || !contains(notDomains, pageHost))
                    && matches(matchCase ? url : lower, hostStart, hostEnd);
        }

        private boolean matches(String url, int hostStart, int hostEnd) {
            if (regex != null) {
                return regex.matcher(url).find();
            }
            if (startAnchor) {
                return matchAt(url, 0, 0);
            }
            if (hostAnchor) {
                // At the start of the host or of one of its labels
                for (int i = hostStart; i < hostEnd; i++) {
                    if ((i == hostStart || url.charAt(i - 1) == '.') && matchAt(url, i, 0)) {
                        return true;
                    }
                }
                return false;
            }
            for (int i = 0; i <= url.length(); i++) {
                if (matchAt(url, i, 0)) {
                    return true;
                }
            }
            return false;
        }

        private boolean matchAt(String url, int u, int p) {
            for (; p < pattern.length(); p++) {
                char c = pattern.charAt(p);
                if (c == '*') {
                    if (p == pattern.length() - 1) {
                        return true;
                    }
                    for (int i = u; i <= url.length(); i++) {
                        if (matchAt(url, i, p + 1)) {
                            return true;
                        }
                    }
                    return false;
                }
                if (u == url.length()) {
                    // The end of the link counts as a separator
                    return c == '^' && p == pattern.length() - 1;
                }
                if (c == '^' ? !isSeparator(url.charAt(u)) : c != url.charAt(u)) {
                    return false;
                }
                u++;
            }
            return !endAnchor || u == url.length();
        }
    }

    /** Filters by a word that a link must contain to match them. */
    private static final class Index {
        final Map<String, List<Filter>> byToken = new HashMap<>();
        final List<Filter> rest = new ArrayList<>();

        void add(Filter f) {
            var token = f.regex != null ? null : bestToken(f);
            if (token == null) {
                rest.add(f);
            } else {
                byToken.computeIfAbsent(token, t -> new ArrayList<>(1)).add(f);
            }
        }

        private String bestToken(Filter f) {
            String best = null;
            int bestSize = 0;
            var p = f.pattern.toLowerCase(Locale.ROOT);
            for (int i = 0; i < p.length(); ) {
                if (!isWord(p.charAt(i))) {
                    i++;
                    continue;
                }
                int end = i;
                while (end < p.length() && isWord(p.charAt(end))) {
                    end++;
                }
                // Must be a complete word in the link, too
                boolean startOk = i > 0 ? p.charAt(i - 1) != '*' : f.hostAnchor || f.startAnchor;
                boolean endOk = end < p.length() ? p.charAt(end) != '*' : f.endAnchor;
                if (startOk && endOk && end - i > 1) {
                    var token = p.substring(i, end);
                    var list = byToken.get(token);
                    int size = (list == null ? 0 : list.size()) + (POOR_TOKENS.contains(token) ? 100_000 : 0);
                    if (best == null || size < bestSize) {
                        best = token;
                        bestSize = size;
                    }
                }
                i = end;
            }
            return best;
        }

        boolean matches(String url, String lower, List<String> tokens, int hostStart, int hostEnd, int type,
                        boolean thirdParty, String pageHost) {
            for (var token : tokens) {
                var list = byToken.get(token);
                if (list != null && any(list, url, lower, hostStart, hostEnd, type, thirdParty, pageHost)) {
                    return true;
                }
            }
            return any(rest, url, lower, hostStart, hostEnd, type, thirdParty, pageHost);
        }

        private static boolean any(List<Filter> list, String url, String lower, int hostStart, int hostEnd,
                                   int type, boolean thirdParty, String pageHost) {
            for (var f : list) {
                if (f.applies(url, lower, hostStart, hostEnd, type, thirdParty, pageHost)) {
                    return true;
                }
            }
            return false;
        }
    }

    private final Index block = new Index();
    private final Index allow = new Index();
    /** Selectors of a single class or ID that apply to all sites. */
    private final Set<String> simpleSelectors = new HashSet<>();
    private final List<String> otherSelectors = new ArrayList<>();
    private final Map<String, List<String>> siteSelectors = new HashMap<>();
    /** Exceptions, by site. The empty string stands for all sites. */
    private final Map<String, Set<String>> shownSelectors = new HashMap<>();
    private int filters;

    /** Adds a list. To be called before the engine is shared with other threads. */
    public void load(Reader list) throws IOException {
        var reader = new BufferedReader(list, 65536);
        for (String line; (line = reader.readLine()) != null; ) {
            line = line.trim();
            if (line.isEmpty() || line.charAt(0) == '!' || line.charAt(0) == '[') {
                continue;
            }
            int hash = line.indexOf('#');
            if (hash >= 0 && line.length() > hash + 2 && addHiding(line, hash)) {
                continue;
            }
            addNetwork(line);
        }
    }

    public int size() {
        return filters;
    }

    /** @return true if the line is a filter for elements, whether it is supported or not */
    private boolean addHiding(String line, int hash) {
        boolean exception;
        int start;
        if (line.startsWith("##", hash)) {
            exception = false;
            start = hash + 2;
        } else if (line.startsWith("#@#", hash)) {
            exception = true;
            start = hash + 3;
        } else {
            return line.startsWith("#?#", hash) || line.startsWith("#$#", hash) || line.startsWith("#@?#", hash);
        }
        var selector = line.substring(start).trim();
        if (selector.isEmpty() || isProcedural(selector)) {
            return true;
        }
        filters++;
        if (hash == 0) {
            if (exception) {
                shownSelectors.computeIfAbsent("", k -> new HashSet<>()).add(selector);
            } else if (isSimple(selector)) {
                simpleSelectors.add(selector);
            } else {
                otherSelectors.add(selector);
            }
            return true;
        }
        boolean everywhere = true;
        var target = new ArrayList<String>();
        for (var domain : line.substring(0, hash).toLowerCase(Locale.ROOT).split(",")) {
            if (domain.startsWith("~")) {
                shownSelectors.computeIfAbsent(domain.substring(1), k -> new HashSet<>()).add(selector);
            } else {
                everywhere = false;
                target.add(domain);
            }
        }
        if (everywhere && !exception) {
            otherSelectors.add(selector);
        }
        for (var domain : target) {
            if (exception) {
                shownSelectors.computeIfAbsent(domain, k -> new HashSet<>()).add(selector);
            } else {
                siteSelectors.computeIfAbsent(domain, k -> new ArrayList<>(2)).add(selector);
            }
        }
        return true;
    }

    /** Regular expressions are slow on Android, and there are tens of thousands of selectors. */
    private static boolean isProcedural(String selector) {
        return (selector.indexOf(':') >= 0 || selector.indexOf('{') >= 0 || selector.indexOf('+') >= 0)
                && PROCEDURAL.matcher(selector).find();
    }

    /** A single class or ID. */
    private static boolean isSimple(String selector) {
        char first = selector.charAt(0);
        if (first != '.' && first != '#' || selector.length() < 2 || Character.isDigit(selector.charAt(1))) {
            return false;
        }
        for (int i = 1; i < selector.length(); i++) {
            char c = selector.charAt(i);
            if (!(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_' || c == '-')) {
                return false;
            }
        }
        return true;
    }

    private void addNetwork(String line) {
        var f = new Filter();
        boolean exception = line.startsWith("@@");
        var text = exception ? line.substring(2) : line;
        int dollar = text.lastIndexOf('$');
        boolean isRegex = text.startsWith("/") && text.lastIndexOf('/') > 0
                && (text.endsWith("/") || dollar > 0 && text.charAt(dollar - 1) == '/');
        if (dollar > 0 && dollar < text.length() - 1 && text.indexOf('/', dollar) < 0
                || dollar > 0 && text.startsWith("domain=", dollar + 1)) {
            if (!parseOptions(f, text.substring(dollar + 1))) {
                return;
            }
            text = text.substring(0, dollar);
        }
        if (isRegex && text.length() > 2 && text.endsWith("/")) {
            try {
                f.regex = Pattern.compile(text.substring(1, text.length() - 1),
                        f.matchCase ? 0 : Pattern.CASE_INSENSITIVE);
            } catch (PatternSyntaxException e) {
                return;
            }
        } else {
            if (text.startsWith("||")) {
                f.hostAnchor = true;
                text = text.substring(2);
            } else if (text.startsWith("|")) {
                f.startAnchor = true;
                text = text.substring(1);
            }
            if (text.endsWith("|")) {
                f.endAnchor = true;
                text = text.substring(0, text.length() - 1);
            }
            while (text.contains("**")) {
                text = text.replace("**", "*");
            }
            if (text.startsWith("*") && !f.startAnchor) {
                text = text.substring(1);
                f.hostAnchor = false;
            }
            if (text.isEmpty() && f.domains == null) {
                // Would block everything
                return;
            }
            f.pattern = f.matchCase ? text : text.toLowerCase(Locale.ROOT);
        }
        (exception ? allow : block).add(f);
        filters++;
    }

    /** @return false if the filter can't be supported */
    private static boolean parseOptions(Filter f, String options) {
        int only = 0;
        int except = 0;
        for (var option : options.split(",")) {
            boolean not = option.startsWith("~");
            var name = (not ? option.substring(1) : option).toLowerCase(Locale.ROOT);
            var type = TYPES.get(name);
            if (type != null) {
                if (not) {
                    except |= type;
                } else {
                    only |= type;
                }
            } else if (name.equals("third-party") || name.equals("3p")) {
                f.party = not ? -1 : 1;
            } else if (name.equals("first-party") || name.equals("1p")) {
                f.party = not ? 1 : -1;
            } else if (name.equals("match-case")) {
                f.matchCase = true;
            } else if (name.startsWith("domain=")) {
                var in = new ArrayList<String>();
                var out = new ArrayList<String>();
                for (var domain : name.substring(7).split("\\|")) {
                    if (domain.startsWith("~")) {
                        out.add(domain.substring(1));
                    } else {
                        in.add(domain);
                    }
                }
                f.domains = in.isEmpty() ? null : in.toArray(new String[0]);
                f.notDomains = out.isEmpty() ? null : out.toArray(new String[0]);
            } else if (!name.equals("important") && !name.equals("all")) {
                return false;
            }
        }
        f.types = only != 0 ? only : ANY_REQUEST & ~except;
        return true;
    }

    private static boolean isWord(char c) {
        return c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '%';
    }

    private static boolean isSeparator(char c) {
        return !(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9'
                || c == '_' || c == '-' || c == '.' || c == '%');
    }

    private static boolean contains(String[] domains, String host) {
        for (var domain : domains) {
            if (host.endsWith(domain) && (host.length() == domain.length()
                    || host.charAt(host.length() - domain.length() - 1) == '.')) {
                return true;
            }
        }
        return false;
    }

    private static List<String> tokens(String lower) {
        var tokens = new ArrayList<String>();
        for (int i = 0; i < lower.length(); i++) {
            int start = i;
            while (i < lower.length() && isWord(lower.charAt(i))) {
                i++;
            }
            if (i - start > 1) {
                tokens.add(lower.substring(start, i));
            }
        }
        return tokens;
    }

    /**
     * @param type one of the constants, or several if it isn't clear what is being requested
     * @param page address of the page that makes the request
     */
    public boolean blocks(String url, int type, HttpUrl page) {
        var target = HttpUrl.parse(url);
        if (target == null || page == null) {
            return false;
        }
        return matches(block, target, type, page) && !matches(allow, target, type, page)
                && !matches(allow, page, DOCUMENT, page);
    }

    private static boolean matches(Index index, HttpUrl target, int type, HttpUrl page) {
        var url = target.toString();
        var lower = url.toLowerCase(Locale.ROOT);
        int hostStart = lower.indexOf("//") + 2;
        // Without the user info, which could be used to imitate another host
        int at = lower.indexOf('@', hostStart);
        int slash = lower.indexOf('/', hostStart);
        if (at > 0 && at < slash) {
            hostStart = at + 1;
        }
        return index.matches(url, lower, tokens(lower), hostStart, hostStart + target.host().length(),
                type, !site(target).equals(site(page)), page.host());
    }

    /** The registered domain, such as example.co.uk. */
    public static String site(HttpUrl url) {
        var domain = url.topPrivateDomain();
        return domain == null ? url.host() : domain;
    }

    /**
     * Selectors of what to hide right away on a page, whatever it contains.
     */
    public List<String> selectorsFor(HttpUrl page) {
        var result = new ArrayList<String>();
        if (matches(allow, page, ELEM_HIDE | DOCUMENT, page)) {
            return result;
        }
        if (!matches(allow, page, GENERIC_HIDE, page)) {
            result.addAll(otherSelectors);
        }
        for (var domain : parents(page.host())) {
            result.addAll(siteSelectors.getOrDefault(domain, List.of()));
        }
        result.removeAll(shown(page));
        return result;
    }

    /**
     * Selectors for the classes and IDs that a page uses. There are too many to try all of them.
     *
     * @param names classes with a leading dot, IDs with a leading hash
     */
    public List<String> selectorsFor(HttpUrl page, Collection<String> names) {
        if (matches(allow, page, ELEM_HIDE | GENERIC_HIDE | DOCUMENT, page)) {
            return new ArrayList<>();
        }
        var result = new ArrayList<String>();
        for (var name : names) {
            if (simpleSelectors.contains(name)) {
                result.add(name);
            }
        }
        result.removeAll(shown(page));
        return result;
    }

    private Set<String> shown(HttpUrl page) {
        var result = new HashSet<>(shownSelectors.getOrDefault("", Set.of()));
        for (var domain : parents(page.host())) {
            result.addAll(shownSelectors.getOrDefault(domain, Set.of()));
        }
        return result;
    }

    private static List<String> parents(String host) {
        var result = new ArrayList<String>();
        result.add(host);
        for (int dot = host.indexOf('.'); dot >= 0; dot = host.indexOf('.', dot + 1)) {
            result.add(host.substring(dot + 1));
        }
        return result;
    }
}
