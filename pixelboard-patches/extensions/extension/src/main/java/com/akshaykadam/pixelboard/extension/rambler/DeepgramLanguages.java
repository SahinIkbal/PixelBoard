package com.akshaykadam.pixelboard.extension.rambler;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

final class DeepgramLanguages {
    // General model language codes from Deepgram's models and languages overview.
    private static final List<String> NOVA_3 = Arrays.asList(
            "ab", "ady", "af", "af-ZA", "ak", "am", "ar", "ar-AE", "ar-DZ", "ar-EG",
            "ar-IQ", "ar-IR", "ar-JO", "ar-KW", "ar-LB", "ar-MA", "ar-PS", "ar-QA", "ar-SA", "ar-SD",
            "ar-SY", "ar-TD", "ar-TN", "as", "as-IN", "az", "be", "bg", "bn", "brx",
            "bs", "ca", "ckb", "cs", "cs-CZ", "cy", "da", "da-DK", "dav", "de",
            "de-AT", "de-CH", "de-DE", "dv", "el", "en", "en-AU", "en-GB", "en-IN", "en-NZ",
            "en-US", "es", "es-419", "et", "eu", "fa", "fi", "fr", "fr-CA", "fy",
            "gl", "gu", "gu-IN", "ha", "he", "hi", "hr", "hu", "hy", "id",
            "is", "is-IS", "it", "ja", "ka", "ka-GE", "kab", "kbd", "kk", "kk-KZ",
            "kln", "kmr", "kn", "ko", "ko-KR", "kok", "ks", "ky", "lg", "lt",
            "luo", "lv", "mhr", "mk", "ml", "mn", "mr", "ms", "ne", "nl",
            "nl-BE", "no", "nr", "or", "pa", "pa-IN", "pl", "ps", "ps-AF", "pt",
            "pt-BR", "pt-PT", "ro", "ru", "rw", "sat", "sd", "si", "sk", "sl",
            "sq", "sr", "sv", "sv-SE", "sw", "ta", "te", "th", "th-TH", "tl",
            "tn", "tr", "tr-TR", "ug", "uk", "ur", "uz", "uz-UZ", "ve", "vi",
            "yo", "zh", "zh-CN", "zh-HK", "zh-Hans", "zh-Hant", "zh-TW", "zu");
    private static final List<String> NOVA_2 = Arrays.asList(
            "bg", "ca", "cs", "da", "da-DK", "de", "de-CH", "el", "en", "en-AU",
            "en-GB", "en-IN", "en-NZ", "en-US", "es", "es-419", "et", "fi", "fr", "fr-CA",
            "hi", "hu", "id", "it", "ja", "ko", "ko-KR", "lt", "lv", "ms",
            "nl", "nl-BE", "no", "pl", "pt", "pt-BR", "pt-PT", "ro", "ru", "sk",
            "sv", "sv-SE", "th", "th-TH", "tr", "uk", "vi", "zh", "zh-CN", "zh-HK",
            "zh-Hans", "zh-Hant", "zh-TW");

    private DeepgramLanguages() {}

    static String supportedOrMultilingual(String model, String code) {
        return code != null && codes(model).contains(code) ? code : "multi";
    }

    static List<Option> options(String model) {
        List<Option> singleLanguages = new ArrayList<>();
        for (String code : codes(model)) {
            Locale locale = Locale.forLanguageTag(code);
            String label = "bn".equals(code) ? "Bengali (বাংলা)" : locale.getDisplayName(Locale.ENGLISH);
            singleLanguages.add(new Option(code, label));
        }
        singleLanguages.sort(Comparator.comparing(option -> option.label));
        singleLanguages.add(0, new Option("multi", "nova-2".equals(model)
                ? "Multilingual (English and Spanish)" : "Multilingual"));
        return singleLanguages;
    }

    private static List<String> codes(String model) {
        return "nova-2".equals(model) ? NOVA_2 : NOVA_3;
    }

    static final class Option {
        final String code;
        private final String label;

        Option(String code, String label) {
            this.code = code;
            this.label = label;
        }

        @Override public String toString() {
            return label;
        }
    }
}
