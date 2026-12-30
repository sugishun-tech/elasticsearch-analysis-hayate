# 日本語フィールドの設定

## どの語を索引に入れるか

`hayate_tokenizer` は原文から切り出した表層を返す。`hayate` アナライザーは同じトークナイザーに `hayate_baseform` と `hayate_key` をこの順で適用する。インデックス作成時と検索時で同じアナライザーを使うと、「東京で働いた」を「東京で働く」で検索できる。助詞を落とす場合は品詞フィルターを明示する。

| コンポーネント | 役割 | 例 |
|---|---|---|
| `hayate` | 原形と検索キーで照合するアナライザー | Ｃ＋＋で働いた。 → c++ / で / 働く |
| `hayate_tokenizer` | 分割、品詞推定、原文位置の記録 | 東京で働いた。 → 東京 / で / 働いた |
| `hayate_baseform` | 辞書の原形へ置換 | 働いた → 働く |
| `hayate_key` | ASCII の小文字化・半角化、半角カナの全角化、濁点合成 | Ｃ＋＋ → c++、ｱﾙﾊﾞｲﾄ → アルバイト |
| `hayate_readingform` | 原文の読みへ置換。カナの読みはひらがなに統一 | 働いた → はたらいた |
| `hayate_part_of_speech` | `stoptags` にある品詞大分類を除外 | 東京 / で / 働いた → 東京 / 働いた |
| `hayate_stemmer` | 指定した長さ以上の全角カタカナ語から末尾の長音を1字除去 | コンピューター → コンピュータ |

下の5行はトークンフィルター。原形・読み・品詞はトークナイザーで確定し、後続のフィルターでも原文の属性を参照する。読みが不明なら現在の語を残す。ローマ字への変換は行わない。`hayate_key` は URL のパスの英字も小文字化する。大文字小文字が必要な値は表層や keyword フィールドにも保持する。

## 分かち書きと属性の確認

```http
POST /_analyze
{
  "tokenizer": "hayate_tokenizer",
  "text": "東京で働いた。",
  "explain": true
}
```

`detail.tokenizer.tokens` の3語目から抜粋した結果を示す。

```json
{
  "token": "働いた", "start_offset": 3, "end_offset": 6,
  "type": "動詞", "position": 2,
  "baseForm": "働く", "partOfSpeech": "動詞", "reading": "はたらいた",
  "inflectionType": "子音動詞カ行", "inflectionForm": "タ形", "unknown": false
}
```

`start_offset` と `end_offset` は Lucene の UTF-16 単位で、終端を含まない。文字フィルターによる位置補正にも対応する。C 版の UTF-8 バイト位置とは単位が異なる。追加の形態素属性は解析中の情報で、自動で検索用フィールドにはならない。

## 求人検索で原形と読みを併用する

本文には原形、サブフィールド `title.kana` には読みを索引する。専門語はインデックスの設定に登録できる。

```http
PUT /jobs-ja
{
  "settings": {
    "analysis": {
      "tokenizer": {
        "jobs": {
          "type": "hayate_tokenizer",
          "user_dictionary_rules": [
            "求人検索エンジン\t求人検索エンジン\t名詞\tキュウジンケンサクエンジン\t*\t*\t-5000"
          ]
        }
      },
      "filter": {
        "skip_particles": {
          "type": "hayate_part_of_speech",
          "stoptags": ["助詞", "助動詞"]
        }
      },
      "analyzer": {
        "terms": {
          "type": "custom",
          "tokenizer": "jobs",
          "filter": ["skip_particles", "hayate_baseform", "hayate_key"]
        },
        "kana": {
          "type": "custom",
          "tokenizer": "jobs",
          "filter": ["hayate_readingform", "hayate_key"]
        }
      }
    }
  },
  "mappings": {
    "properties": {
      "title": {
        "type": "text",
        "analyzer": "terms",
        "fields": {
          "kana": { "type": "text", "analyzer": "kana" }
        }
      }
    }
  }
}

POST /jobs-ja/_analyze
{ "analyzer": "kana", "text": "求人検索エンジン" }

PUT /jobs-ja/_doc/1?refresh=true
{ "title": "求人検索エンジンを開発する" }

GET /jobs-ja/_search
{ "query": { "multi_match": { "query": "求人検索エンジン", "fields": ["title^2", "title.kana"] } } }

GET /jobs-ja/_search
{ "query": { "term": { "title.kana": "きゅうじんけんさくえんじん" } } }
```

最後の例は登録した語の読み1個を完全一致で引く。ひらがなの長い検索語を `match` で改めて解析すると、文脈によって別の分割になる場合がある。

## オプションと制限

- `hayate` と `hayate_tokenizer` は `discard_punctuation`（既定 `true`）と `user_dictionary_rules`（既定は空）に対応。句読点等の Unicode 句読記号だけから成るトークンを既定で除外する。絵文字、C++、URL、カンマ区切りの数値は残る。C 版の全表層を確認する場合は `discard_punctuation: false` を使う。
- 辞書の1行は単語だけ、あるいは hayate の7列 TSV。列は表層、原形、品詞、読み、活用型、活用形、整数コストの順。JSON ではタブを `\t` と書く。単語だけなら名詞、原形はその単語、コスト0として扱う。表層は空白を含まない1〜128コードポイント、コストは −1,000,000〜1,000,000。カナは幅と結合濁点をそろえて照合し、英数字は大小と幅を区別する。左から最長一致、同じ見出しなら最低コスト、同額なら先着を採用。保護した URL などの内部は分割しない。
- 辞書はインラインで指定する。Kuromoji の CSV 辞書やファイルパス指定、バイナリの .hyd 読み込み、解析モードの切替、N-best、複合語の同義語展開には非対応。形態素の分割規約と品詞は hayate に従う。
- `hayate_part_of_speech` の `stoptags` が未指定または空なら「助詞」「助動詞」「特殊」を除外する。除外した語の位置の間隔は保つ。`hayate_stemmer` の `minimum_length` は既定4、最小2。半角カナには先に `hayate_key` を適用する。
- モデルは最初の解析時に読み込み、プラグインのクラスローダー内で共有する。辞書は各設定に属し、解析中のバッファはスレッド間で共有しない。空白で区切った部分ごとに文脈を判定する。空白を含まない連続部分が262,144 UTF-16単位を超えるとエラーになる。長文は文や段落ごとに分割する。極端に長い単一トークンには Lucene の長さ制限も適用される。
- 既存の索引にプラグインを導入しても、過去の文書の解析結果は変わらない。辞書や索引時の解析方法を変える場合は新しいインデックスに再索引して検索結果を確認する。
