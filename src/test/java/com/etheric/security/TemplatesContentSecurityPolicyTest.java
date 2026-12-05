package com.etheric.security;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The Content-Security-Policy has no {@code 'unsafe-inline'}: the browser silently drops an inline
 * {@code <style>}, {@code <script>} or {@code on*} handler, while the server keeps returning 200.
 * The templates are scanned here, so such a change fails the build instead of the page.
 */
class TemplatesContentSecurityPolicyTest {

    private static final Path TEMPLATES = Paths.get("src/main/resources/templates");
    private static final Path STATIC_RESOURCES = Paths.get("src/main/resources/META-INF/resources");

    private record Blocked(Pattern pattern, String fix) {
    }

    private static final List<Blocked> BLOCKED = List.of(
            new Blocked(Pattern.compile("<style\\b"), "inline stylesheet: move it to META-INF/resources/css"),
            new Blocked(Pattern.compile("\\sstyle\\s*="), "inline style attribute: use a class in a stylesheet"),
            new Blocked(Pattern.compile("<script\\b(?![^>]*\\bsrc\\s*=)"), "inline script: move it to a static .js file"),
            new Blocked(Pattern.compile("\\son[a-z]+\\s*="), "inline event handler: add a listener in admin-console.js"),
            new Blocked(Pattern.compile("<\\s*(iframe|object|embed|base)\\b"), "framed or active content"));

    private static final Pattern STYLESHEET_LINK = Pattern.compile("<link\\s[^>]*href=\"(/[^\"?]+\\.css)\"");

    @Test
    void policyAllowsNoInlineCode() {
        assertFalse(SecurityHeadersFilter.CONTENT_SECURITY_POLICY.contains("unsafe-"));
        assertTrue(SecurityHeadersFilter.CONTENT_SECURITY_POLICY.contains("frame-ancestors 'none'"));
    }

    @Test
    void policyHasNoFormAction() {
        // The browser checks form-action on the redirect that follows a form submission. Consent
        // and registration with a return_uri redirect to the client application, so any
        // restriction here makes the browser block the end of the flow.
        assertTrue(Arrays.stream(SecurityHeadersFilter.CONTENT_SECURITY_POLICY.split(";"))
                        .noneMatch(directive -> directive.trim().startsWith("form-action")),
                "form-action must not be set, see SecurityHeadersFilter");
    }

    @Test
    void templatesContainNothingThePolicyBlocks() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : templates()) {
            List<String> lines = Files.readAllLines(file);
            for (int i = 0; i < lines.size(); i++) {
                for (Blocked rule : BLOCKED) {
                    if (rule.pattern().matcher(lines.get(i)).find()) {
                        violations.add(TEMPLATES.relativize(file) + ":" + (i + 1) + "  " + rule.fix()
                                + "  [" + snippet(lines.get(i)) + "]");
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(),
                () -> "SecurityHeadersFilter sends a Content-Security-Policy that makes the browser drop all of this:\n"
                        + String.join("\n", violations));
    }

    @Test
    void everyStylesheetUsedByATemplate_isAServedStaticFile() throws IOException {
        List<String> missing = new ArrayList<>();
        for (Path file : templates()) {
            Matcher link = STYLESHEET_LINK.matcher(Files.readString(file));
            while (link.find()) {
                if (!Files.isRegularFile(STATIC_RESOURCES.resolve(link.group(1).substring(1)))) {
                    missing.add(TEMPLATES.relativize(file) + " -> " + link.group(1));
                }
            }
        }
        assertTrue(missing.isEmpty(), () -> "Stylesheet not found under " + STATIC_RESOURCES + ":\n"
                + String.join("\n", missing));
    }

    private static List<Path> templates() throws IOException {
        try (Stream<Path> files = Files.walk(TEMPLATES)) {
            return files.filter(path -> path.toString().endsWith(".html")).toList();
        }
    }

    private static String snippet(String line) {
        String text = line.strip().replaceAll("\\s+", " ");
        return text.length() <= 60 ? text : text.substring(0, 60) + "…";
    }
}
