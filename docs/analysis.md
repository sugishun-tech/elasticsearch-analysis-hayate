# 日本語フィールドの設定

## モデルを選ぶ

Elasticsearch 8・9 の単独版と併用版には、次の3モデルを同梱している。`hayate_tokenizer`、アナライザー `hayate` と `hayate_completion` で `model` を指定できる。値は小文字で指定する。省略時は `juman`。使用したモデルの境界・タグ推定用テーブルを初回に読み込み、同じプラグイン内でモデルごとに共有する。

| model | 学習データと辞書 | 分割の特徴 |
|---|---|---|
| `juman` | KWDLC と JUMAN | 0.3.0 と同じ既定モデル。技術用語や URL の保護あり |
| `ipadic` | UD Japanese-GSD と IPADIC | UD の語境界を学習し、既存の辞書補正・反復補正・書式保護を適用 |
| `unidic` | UD Japanese-GSD と UniDic | 短単位を重視。上の3種類の補正を省き、明示した追加辞書は適用 |

`model` で学習済みモデルを選び、`mode` で複合語の処理などを指定する。C 版の分割とそろえる場合は `mode: raw` を使う。`search` では複合語の追加、`normal` では結合が起こり得る。辞書名が同じでも MeCab や Kuromoji との出力一致は保証されない。品詞には辞書由来の大分類を使う。UD の UPOS タグや係り受けは出力しない。

```http
POST /_analyze
{
  "tokenizer": { "type": "hayate_tokenizer", "model": "unidic", "mode": "raw" },
  "text": "東京で働いた。C++とPython3"
}
```

| model | 上の入力に対する raw の表層 |
|---|---|
| `juman` | `東京 で 働いた 。 C++ と Python3` |
| `ipadic` | `東京 で 働い た 。 C++ と Python3` |
| `unidic` | `東京 で 働い た 。 C + + と Python 3` |

`unidic` は記号や数字を含む語も分割することがある。`C++` のような語を保ちたい場合は追加辞書を指定するか、別のモデルのフィールドを用意する。UniDic の読みは発音形を使う。例えば「東京」の読みは `とーきょー` で、入力補完のローマ字は `to-kyo-` になる。他の2モデルでは `とうきょう` と `toukyou` になる。

次の例では同じテキストを3通りで索引し、フィールドごとに対応するアナライザーで検索できる。`body.suw` は短単位の表層と句読点を残し、`body` と `body.ipa` は標準の原形化・品詞除外などを適用する。

```http
PUT /hayate-models
{
  "settings": {
    "analysis": {
      "tokenizer": {
        "suw_tokens": { "type": "hayate_tokenizer", "model": "unidic", "mode": "raw" }
      },
      "analyzer": {
        "suw": { "type": "custom", "tokenizer": "suw_tokens" },
        "ipa": { "type": "hayate", "model": "ipadic" }
      }
    }
  },
  "mappings": {
    "properties": {
      "body": {
        "type": "text", "analyzer": "hayate",
        "fields": {
          "suw": { "type": "text", "analyzer": "suw" },
          "ipa": { "type": "text", "analyzer": "ipa" }
        }
      }
    }
  }
}

POST /hayate-models/_analyze
{ "field": "body.suw", "text": "東京で働いた。" }
```

既存フィールドのモデルを変更する場合は、新しい設定でインデックスを作成し、文書を再索引する。自作モデルを使う場合は[既定モデルの差し替え](development.md#自作モデルを使う)を参照。

## C 版と同じ分割を使う

`hayate_tokenizer` の `mode: raw` は空白を飛ばし、句読点を残す。複合語の追加・結合や未知語の再分割は行わない。`discard_punctuation` と `discard_compound_token` の値にかかわらずこの動作になる。N-best との併用や標準アナライザー `hayate` への `raw` 指定はできない。

```http
POST /_analyze
{
  "tokenizer": { "type": "hayate_tokenizer", "mode": "raw" },
  "text": "関西国際空港 。",
  "explain": true
}
```

結果は「関西」「国際」「空港」「。」の4語。同じモデルと7列 TSV で C CLI と照合する場合は、1行ずつ渡し、文字フィルター、トークンフィルター、CSV 分割ルールを付けない。位置は UTF-16 単位で返る。[検証手順](development.md#c-版との照合)も参照。

## Kuromoji から移行する

解析コンポーネント名の `kuromoji` を `hayate` に置換して使う。辞書のファイル名・見出し語・インデックス名は置換対象外。次の3つは名前を変えずに使える。

- `ja_stop` は日本語のストップワードを除く。
- `hiragana_uppercase` は「ぁ」を「あ」に変換する。
- `katakana_uppercase` は「ッ」を「ツ」に変換する。

**旧インデックスを残して移行する場合** は公式 `analysis-kuromoji` を残し、Hayate の `-coexist-` 付き ZIP を全ノードに入れる。上の3つを公式側に任せるため、単独版と公式版の名前の衝突を避けられる。公式版を使わない環境では単独版を選ぶ。Hayate の2種類の ZIP は同時には入れられない。

```http
PUT /jobs-v2
{
  "settings": {
    "analysis": {
      "tokenizer": {
        "ja": {
          "type": "hayate_tokenizer",
          "mode": "search",
          "discard_compound_token": true,
          "user_dictionary_rules": [
            "東京大学,東京 大学,トウキョウ ダイガク,カスタム名詞"
          ]
        }
      },
      "filter": {
        "latin": { "type": "hayate_readingform", "use_romaji": true }
      },
      "analyzer": {
        "search_ja": {
          "type": "custom",
          "char_filter": ["hayate_iteration_mark"],
          "tokenizer": "ja",
          "filter": ["hayate_baseform", "hayate_part_of_speech", "cjk_width", "ja_stop", "hayate_stemmer", "lowercase"]
        },
        "romaji": { "type": "custom", "tokenizer": "ja", "filter": ["latin", "lowercase"] }
      }
    }
  },
  "mappings": {
    "properties": { "title": { "type": "text", "analyzer": "search_ja" } }
  }
}

POST /jobs-v2/_analyze
{ "analyzer": "romaji", "text": "東京大学" }
```

最後の例は `tōkyō` と `daigaku` を返す。入力補完で使う `hayate_completion` は「東京」から「東京」と `toukyou` を同じ位置に出す。ローマ字の規則は用途によって異なる。

## コンポーネントと既定値

| 名前 | 動作・設定 |
|---|---|
| `hayate` | 幅正規化 → 分割 → 原形 → 品詞除外 → ストップワード除外 → 長音処理 → 小文字化。`mode`、ユーザー辞書、`stopwords` / `stopwords_path`、`stopwords_case` に対応。句読点と複合語の追加出力を抑える |
| `hayate_tokenizer` | 表層、原形、読み、品詞、位置情報を生成。既定は `mode: search`、`discard_punctuation: true`、`discard_compound_token: false` |
| `hayate_iteration_mark` | 文字フィルター。「時々いすゞ」→「時時いすず」。`normalize_kanji` と `normalize_kana` は既定で両方 true |
| `hayate_baseform` | 活用語を原形に置換。「働いた」→「働く」 |
| `hayate_part_of_speech` | `stoptags` / `stoptags_path` に指定した品詞を除外。省略時は助詞・助動詞・判定詞・接続詞・記号・フィラー・非言語音・その他-間投を除外。元の位置の間隔を維持 |
| `hayate_readingform` | 既定はカタカナ。`use_romaji: true` でローマ字、独自設定 `use_hiragana: true` でひらがな。両方 true は不可 |
| `hayate_stemmer` | カタカナ語末の長音を1字除去。`minimum_length` は既定4、下限1 |
| `hayate_number` | 漢数字・全角数字・小数・桁区切りを正規化。「三万二千」→「32000」。小数点を残すには `discard_punctuation: false` を推奨。空白や位置の飛びを越えて結合しない |
| `hayate_stop` / `ja_stop` | `stopwords` / `stopwords_path`、`ignore_case`（false）、`remove_trailing`（true）。`_japanese_` は既定語群、`_none_` は除外なし。末尾の入力途中の語は `remove_trailing: false` で保持 |
| `hayate_completion` | アナライザーとトークンフィルターの両方に登録。`mode` は `index`（既定）と `query`。アナライザーは幅正規化・normal 分割・補完・小文字化を行う |
| `hayate_key` | Hayate 独自。ASCII を半角小文字にし、半角カナの全角化と濁点合成を行う |

原形・品詞・辞書の読みを使う場合は `hayate_tokenizer` と組み合わせる。他のトークナイザーで Hayate の形態素属性がない場合、原形・品詞フィルターは入力をそのまま通し、読みと補完には表層の仮名を使う。

### 分割モードと互換性の範囲

- `search`（既定）、`normal`、`extended` はいずれも指定したモデルを使う。既知名詞の連続から辞書や地名・組織名などの規則で複合語を検出する（最大4語、24 UTF-16 単位）。既定の `juman` の場合、`normal` では「関西国際空港」を1語にまとめ、`search` では「関西」「国際」「空港」に加え、同じ開始位置に全体を長さ3の語として出す。`discard_compound_token: true` なら追加しない。`extended` では未知語をコードポイント単位に分割する。
- `nbest_cost`（既定 −1）に正数を指定すると、Hayate の境界スコアから分割・結合の追加コストを計算し、最良経路とのコスト差が指定値以内の経路に含まれる語も出す。既知語を2語に分ける候補や、隣接する名詞の結合候補などを扱う。ユーザー辞書で指定した分割は維持する。
- `nbest_examples` に `"/箱根山-箱根/成田空港-成田/"` のように「入力-出したい語」を並べると、全例に必要なコストを自動計算する。空白を含む例や候補に存在しない語は設定エラーになる。`nbest_cost` との併用時は大きい方を使う。
- 既定の `juman` の分割と品詞は Kuromoji と異なる。例として「働いた」は `juman` では1語、Kuromoji では「働い」「た」になる。原形が同じでも位置、読み、フレーズ検索結果が変わり得る。品詞は元の大分類・辞書指定のラベルに加え、細分類から `助詞-格助詞-一般` などの IPADIC 名を推定する。姓・名の区別などは復元できない。URL、C++、桁区切り数値などは `juman` と `ipadic` で保護処理も適用される。
- 既存の索引は自動で変換されない。新インデックスで代表的な文の `_analyze` と検索結果を比較し、再索引してからエイリアスを切り替える。

### 辞書・設定ファイル

`user_dictionary_rules` は1行1要素の配列。`user_dictionary` は UTF-8 ファイルの相対パス。両方同時には指定しない。`stopwords_path` と `stoptags_path` も同じく、各ノードの Elasticsearch 設定ディレクトリ配下に同じファイルを置く。例は `analysis/user.csv`。ファイルはファクトリー生成時に読み込む。空行と先頭が `#` のコメント行を無視する。7列 TSV では `#求人` のような見出しを使える。コメントは `#` 単独か `#` と半角空白で始める。

- CSV は「表層,空白区切りの分割,空白区切りの読み,品詞」。分割を連結した表記と表層、分割数と読み数が一致する必要がある。重複はエラー。`lenient: true` なら先着を採用する。
- N-best を含む全モードで単語のみ、または7列 TSV（表層、原形、品詞、読み、活用型、活用形、整数コスト）も使える。原形 `*` は入力の表層を使う。正規化後に同じ見出しなら最低コスト、同額なら先着を採用する。コストの範囲は −1,000,000〜1,000,000。
- 表層は空白なしの1〜128コードポイント。カナの幅と結合濁点をそろえ、左から最長一致で照合する。英数字の幅と大小は区別する。アナライザーが先に幅正規化する場合は辞書側も合わせる。バイナリの .hyd は読まない。

旧版からの変更点は[変更履歴](../CHANGELOG.md)を参照。\n\n## 分かち書きと属性の確認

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
{ "query": { "term": { "title.kana": "キュウジンケンサクエンジン" } } }
```

最後の例は登録した語の読み1個を完全一致で引く。カナの長い検索語を `match` で改めて解析すると、文脈によって別の分割になる場合がある。

## 長文の扱い

モデルは最初の解析時に読み込み、プラグインのクラスローダー内で共有する。辞書は各設定に属し、解析中のバッファはスレッド間で共有しない。空白で区切った部分ごとに文脈を判定する。空白を含まない連続部分が262,144 UTF-16単位を超えるとエラーになる。長文は文や段落ごとに分割する。極端に長い単一トークンには Lucene の長さ制限も適用される。
