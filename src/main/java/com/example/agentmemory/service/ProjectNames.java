package com.example.agentmemory.service;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

final class ProjectNames {
    private static final Pattern LEGACY = Pattern.compile(
            "^([A-Za-z][A-Za-z0-9_-]{1,39})(?=\\s|\\p{IsHan}).*(?:项目|发布|上线|报告|回归|审批|流程|部署|负责人|交付|版本|测试|规则|截止|接口|文档)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern EXPLICIT = Pattern.compile(
            "(?:项目|代号)\\s*[「『“\"]?\\s*[a-z][a-z0-9_-]*"
            + "|(?<![a-z0-9_-])[a-z][a-z0-9_-]*\\s*[」』”\"]?\\s*(?:的\\s*)?(?:项目|发布|上线|部署|回归|报告|审批)"
            + "|(?:接手|负责|维护)\\s*[「『“\"]?[\\p{IsHan}]{2,16}?\\s*[」』”\"]?(?:的)?(?:项目|发布|上线|部署|回归|报告)");

    private ProjectNames() {}

    static String key(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFKC)
                .replaceAll("(?U)\\s+", " ").strip().toLowerCase(Locale.ROOT);
    }

    static Pattern mention(String projectKey) {
        return Pattern.compile("(?<![a-z0-9_-])" + Pattern.quote(projectKey) + "(?![a-z0-9_-])");
    }

    static boolean explicitReference(String normalizedQuestion) {
        return EXPLICIT.matcher(normalizedQuestion).find();
    }

    static String legacyName(String label) {
        var match = LEGACY.matcher(label);
        return match.find() ? match.group(1) : null;
    }
}
