package tech.sugishun.hayate;

import java.util.Set;

/**
 * IPADIC aliases for the different categories in HTAG0001. Keep the original label
 * (including a literal user dictionary tag) for exact matches. The two tagsets
 * are not isomorphic: e.g. JUMAN does not distinguish given names from surnames.
 */
final class PosTags {
    private PosTags() {}

    // JUMAN splits copulas from auxiliaries. Symbols use the inferred 記号
    // alias below, so a full-width letter tagged 特殊 is still searchable.
    private static final Set<String> DEFAULTS = Set.of(
        "助詞", "助動詞", "判定詞", "接続詞", "記号", "フィラー", "非言語音", "その他-間投"
    );

    static Set<String> defaults() {
        return DEFAULTS;
    }

    static boolean matches(Tags.Tag tag, Set<String> stop) {
        if (stop.isEmpty()) return false;
        // IPADIC and UniDic can label letters as symbols. As for CSV labels,
        // keep them unless the complete stop tag is requested.
        if (tag.pos().equals("記号") && (tag.subcategory().equals("アルファベット")
                || tag.subcategory().equals("文字")))
            return stop.contains("記号-アルファベット") || stop.contains("記号-" + tag.subcategory());
        if (stop.contains(tag.pos()) || (tag.unknown() && stop.contains("未知語"))) return true;
        // CSV entries may already carry a fully qualified particle or symbol tag.
        if (tag.pos().startsWith("助詞-") && stop.contains("助詞")) return true;
        if (tag.pos().startsWith("記号-") && !tag.pos().equals("記号-アルファベット") && stop.contains("記号"))
            return true;
        String alias = switch (tag.pos()) {
            case "判定詞" -> "助動詞";
            case "助詞" -> particle(tag);
            case "特殊", "補助記号" -> symbol(tag);
            case "名詞" -> noun(tag);
            case "動詞" -> "動詞-自立";
            case "形容詞" -> tag.inflectionType().startsWith("イ形容詞") || tag.inflectionType().startsWith("形容詞")
                    ? "形容詞-自立" : "名詞-形容動詞語幹";
            case "形状詞" -> "名詞-形容動詞語幹";
            case "副詞" -> "副詞-一般";
            case "指示詞" -> switch (tag.subcategory()) {
                case "名詞形態指示詞" -> "名詞-代名詞-一般";
                case "連体詞形態指示詞" -> "連体詞";
                case "副詞形態指示詞" -> "副詞-助詞類接続";
                default -> null;
            };
            case "接尾辞" -> suffix(tag);
            case "接頭辞" -> switch (tag.subcategory()) {
                case "動詞接頭辞" -> "接頭詞-動詞接続";
                case "イ形容詞接頭辞", "ナ形容詞接頭辞" -> "接頭詞-形容詞接続";
                default -> switch (tag.lemma()) {
                    case "約", "第", "毎時" -> "接頭詞-数接続";
                    default -> "接頭詞-名詞接続";
                };
            };
            default -> null;
        };
        if (alias == null) return false;
        if (stop.contains(alias)) return true;
        // Hayate also accepts a broad class. Use only known parents of inferred
        // tags here, never split an arbitrary label supplied by a user.
        return switch (alias) {
            case "助詞-格助詞-一般" -> stop.contains("助詞-格助詞");
            case "名詞-固有名詞-地域-一般" -> stop.contains("名詞-固有名詞-地域") || stop.contains("名詞-固有名詞");
            case "名詞-固有名詞-人名-一般" -> stop.contains("名詞-固有名詞-人名") || stop.contains("名詞-固有名詞");
            case "名詞-固有名詞-組織", "名詞-固有名詞-一般" -> stop.contains("名詞-固有名詞");
            case "名詞-代名詞-一般" -> stop.contains("名詞-代名詞");
            default -> alias.startsWith("記号-") && !alias.equals("記号-アルファベット") && stop.contains("記号")
                    || alias.startsWith("接頭詞-") && stop.contains("接頭詞")
                    || alias.startsWith("名詞-接尾-") && stop.contains("名詞-接尾");
        };
    }

    private static String particle(Tags.Tag tag) {
        // For example JUMAN groups は with だけ, and の with けど.
        return switch (tag.lemma()) {
            case "は", "も", "こそ", "さえ", "すら", "しか" -> "助詞-係助詞";
            case "の" -> "助詞-連体化";
            case "か" -> "助詞-副助詞／並立助詞／終助詞";
            case "や", "とか", "やら", "たり", "だり" -> "助詞-並立助詞";
            case "まで", "かも" -> "助詞-副助詞";
            default -> switch (tag.subcategory()) {
                case "格助詞" -> "助詞-格助詞-一般";
                case "副助詞" -> "助詞-副助詞";
                case "接続助詞" -> "助詞-接続助詞";
                case "終助詞" -> "助詞-終助詞";
                default -> null;
            };
        };
    }

    private static String noun(Tags.Tag tag) {
        return switch (tag.subcategory()) {
            case "数詞" -> "名詞-数";
            case "サ変名詞" -> "名詞-サ変接続";
            case "時相名詞" -> "名詞-副詞可能";
            case "副詞的名詞" -> "名詞-非自立-副詞可能";
            case "形式名詞" -> "名詞-非自立-一般";
            case "地名" -> "名詞-固有名詞-地域-一般";
            case "組織名" -> "名詞-固有名詞-組織";
            case "人名" -> "名詞-固有名詞-人名-一般";
            case "固有名詞" -> "名詞-固有名詞-一般";
            case "普通名詞" -> switch (tag.lemma()) {
                case "私", "わたし", "わたくし", "僕", "俺", "あなた", "彼", "彼女",
                     "自分", "誰", "われわれ", "我々", "みんな" -> "名詞-代名詞-一般";
                default -> "名詞-一般";
            };
            default -> null;
        };
    }

    private static String suffix(Tags.Tag tag) {
        return switch (tag.subcategory()) {
            case "名詞性名詞助数辞" -> "名詞-接尾-助数詞";
            case "名詞性特殊接尾辞" -> switch (tag.lemma()) {
                case "市", "町", "村", "県", "都", "府", "区", "郡" -> "名詞-接尾-地域";
                default -> "名詞-接尾-副詞可能";
            };
            case "名詞性名詞接尾辞" -> switch (tag.lemma()) {
                case "様", "君", "さん", "氏", "ちゃん", "さま" -> "名詞-接尾-人名";
                case "化" -> "名詞-接尾-サ変接続";
                default -> "名詞-接尾-一般";
            };
            case "動詞性接尾辞" -> switch (tag.lemma()) {
                case "ます", "れる", "られる", "せる", "させる" -> "助動詞";
                default -> "動詞-非自立";
            };
            case "形容詞性述語接尾辞" -> switch (tag.lemma()) {
                case "ない", "たい" -> "助動詞";
                default -> "形容詞-接尾";
            };
            case "形容詞性名詞接尾辞" -> "名詞-接尾-形容動詞語幹";
            default -> "名詞-接尾-一般";
        };
    }

    private static String symbol(Tags.Tag tag) {
        return switch (tag.subcategory()) {
            case "句点" -> "記号-句点";
            case "読点" -> "記号-読点";
            case "括弧始" -> "記号-括弧開";
            case "括弧終" -> "記号-括弧閉";
            case "空白" -> "記号-空白";
            default -> tag.lemma().length() == 1 && Character.isLetter(tag.lemma().charAt(0))
                    ? "記号-アルファベット" : "記号-一般";
        };
    }
}
