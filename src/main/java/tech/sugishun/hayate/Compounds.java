package tech.sugishun.hayate;

import java.util.Set;

/** Bounded noun chunks. Prefer a lexical entry, then recognize productive Japanese name patterns. */
final class Compounds {
    private Compounds() {}

    private static final Set<String> PLACE_HEADS = Set.of(
        "山", "岳", "川", "湖", "湾", "島", "海", "半島", "諸島", "平野", "山脈", "高原", "地方", "温泉",
        "公園", "神社", "神宮", "寺", "城", "大橋", "駅", "港", "空港", "線", "道路", "タワー");
    private static final Set<String> ORGANIZATION_HEADS = Set.of(
        "大学", "学院", "高校", "学校", "学園", "病院", "銀行", "新聞", "新聞社", "放送", "電力", "電鉄",
        "鉄道", "航空", "美術館", "博物館", "図書館", "研究所", "出版社", "商事", "工業", "製作所");
    private static final Set<String> TITLES = Set.of("員", "士", "者", "師", "官", "職", "長");

    static boolean noun(Engine.Token item, UserDictionary dictionary) {
        Tags.Tag tag = item.tag();
        return tag.pos().equals("名詞") && !tag.unknown() && !dictionary.owns(tag)
            && !tag.subcategory().equals("数詞");
    }

    private static boolean name(Tags.Tag tag) {
        return switch (tag.subcategory()) {
            case "地名", "人名", "組織名", "固有名詞" -> true;
            default -> false;
        };
    }

    static int length(Engine.Token[] words, int start, UserDictionary dictionary) {
        if (!noun(words[start], dictionary)) return 1;
        boolean proper = name(words[start].tag());
        int best = 1;
        StringBuilder text = new StringBuilder(words[start].surface());
        for (int j = start + 1; j < Math.min(start + 4, words.length); j++) {
            Engine.Token item = words[j];
            if (!noun(item, dictionary) || name(item.tag())) break;
            String head = item.surface();
            if (text.length() + head.length() > 24) break;
            text.append(head);
            if (text.length() < 3) continue;
            if (proper && (PLACE_HEADS.contains(head) || ORGANIZATION_HEADS.contains(head))
                    || j == start + 2 && TITLES.contains(head)
                    || "名詞".equals(Engine.INSTANCE.basePos(text.toString()))) {
                best = j - start + 1;
            }
        }
        return best;
    }

    static Engine.Token join(Engine.Token[] words, int start, int length) {
        StringBuilder surface = new StringBuilder(), reading = new StringBuilder();
        boolean known = true;
        for (int j = start; j < start + length; j++) {
            surface.append(words[j].surface());
            String kana = words[j].tag().reading();
            known &= !kana.equals("*");
            reading.append(kana);
        }
        String text = surface.toString();
        var head = words[start + length - 1];
        String category = PLACE_HEADS.contains(head.surface()) ? "地名"
            : ORGANIZATION_HEADS.contains(head.surface()) ? "組織名" : "普通名詞";
        var tag = new Tags.Tag(text, "名詞", known ? reading.toString() : "*", "*", "*", false, category);
        return new Engine.Token(text, words[start].start(), head.end(), tag);
    }
}
