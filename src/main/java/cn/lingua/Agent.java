package cn.lingua;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.regex.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

record Query(String text, String src, String dst, boolean cloud) {}

record Result(
    Entry entry, int balance, List<String> matches, List<Example> examples, boolean cached) {}

record Line(
    String output,
    String engine,
    List<String> matches,
    List<Example> refs,
    String issues,
    boolean cached) {}

record Download(byte[] bytes, int cost, int count, int balance, int warnings) {}

@Service
class Agent {
  static final Map<String, String> LANG = Map.of("zh", "简体中文", "en", "英语", "ja", "日语", "ko", "韩语");
  final Memory memory;
  final Ledger ledger;
  final LocalModel model;
  final StringRedisTemplate redis;
  final Qwen qwen;
  final ObjectMapper json;

  Agent(
      Memory memory,
      Ledger ledger,
      LocalModel model,
      StringRedisTemplate redis,
      Qwen qwen,
      ObjectMapper json) {
    this.memory = memory;
    this.ledger = ledger;
    this.model = model;
    this.redis = redis;
    this.qwen = qwen;
    this.json = json;
  }

  static void languages(String src, String dst) {
    if (src == null || dst == null || !LANG.containsKey(src) || !LANG.containsKey(dst))
      throw new IllegalArgumentException("请选择支持的语种。");
    if (src.equals(dst)) throw new IllegalArgumentException("原文和译文语言相同，请切换目标语言。");
  }

  static String detect(String t) {
    if (t.matches("(?s).*[ぁ-ヿ].*")) return "ja";
    if (t.matches("(?s).*[가-힣].*")) return "ko";
    if (t.matches("(?s).*\\p{IsHan}.*")) return "zh";
    return "en";
  }

  static int cost(String text) {
    return Math.max(1, (text.codePointCount(0, text.length()) + 99) / 100);
  }

  static List<String> digits(String s) {
    return Pattern.compile("[0-9]+").matcher(s).results().map(MatchResult::group).sorted().toList();
  }

  static String check(String input, String output, String dst, List<Term> terms) {
    var issues = new ArrayList<String>();
    if (!digits(input).equals(digits(output))) issues.add("数字有变化");
    if (terms.stream()
        .anyMatch(
            t -> !output.toLowerCase(Locale.ROOT).contains(t.preferred().toLowerCase(Locale.ROOT))))
      issues.add("术语未全部采用");
    if (input.strip().equalsIgnoreCase(output.strip())) issues.add("原文与译文相同");
    if (output.isBlank()
        || output.length() > input.length() * 6 + 30
        || input.length() > output.length() * 6 + 30) issues.add("长度异常");
    if (!output.matches(
        switch (dst) {
          case "zh" -> "(?s).*\\p{IsHan}.*";
          case "ja" -> "(?s).*[ぁ-ヿ\\p{IsHan}].*";
          case "ko" -> "(?s).*[가-힣].*";
          default -> "(?s).*[A-Za-z].*";
        })) issues.add("请核对目标语言");
    return String.join("、", issues);
  }

  String local(String input, String src, String dst, List<Term> terms) {
    if (terms.isEmpty()) return model.translate(List.of(input), src, dst).getFirst();
    if (terms.getFirst().term().equalsIgnoreCase(input.strip()))
      return terms.getFirst().preferred();
    List<String> segments = new ArrayList<>();
    List<String> parts = new ArrayList<>();
    var matcher =
        Pattern.compile(
                terms.stream()
                    .map(t -> Memory.pattern(t.term()).pattern())
                    .collect(java.util.stream.Collectors.joining("|")),
                Pattern.CASE_INSENSITIVE)
            .matcher(input);
    int pos = 0;
    while (matcher.find()) {
      if (pos < matcher.start()) {
        parts.add(null);
        segments.add(input.substring(pos, matcher.start()));
      }
      String hit = matcher.group();
      parts.add(
          terms.stream()
              .filter(t -> t.term().equalsIgnoreCase(hit))
              .findFirst()
              .orElseThrow()
              .preferred());
      pos = matcher.end();
    }
    if (pos < input.length()) {
      parts.add(null);
      segments.add(input.substring(pos));
    }
    Iterator<String> translated =
        segments.isEmpty()
            ? Collections.emptyIterator()
            : model.translate(segments, src, dst).iterator();
    StringBuilder out = new StringBuilder();
    for (String word : parts) {
      String piece = word == null ? translated.next() : word;
      if ((dst.equals("en") || dst.equals("ko"))
          && !out.isEmpty()
          && !piece.isEmpty()
          && Character.isLetterOrDigit(out.charAt(out.length() - 1))
          && Character.isLetterOrDigit(piece.charAt(0))) out.append(" ");
      out.append(piece);
    }
    return out.toString().strip();
  }

  Line line(String input, String src, String dst, boolean cloud, List<Term> glossary) {
    var terms = Memory.matches(glossary, src, dst, input);
    var match = terms.stream().map(t -> t.term() + " → " + t.preferred()).toList();
    var refs = cloud ? memory.find(input, src, dst) : List.<Example>of();
    String key;
    try {
      var digest =
          MessageDigest.getInstance("SHA-256")
              .digest(json.writeValueAsBytes(List.of(src, dst, input, match, refs, cloud)));
      key = "lingua:v3:" + HexFormat.of().formatHex(digest);
    } catch (Exception e) {
      throw new IllegalStateException();
    }
    String res = null;
    String engine = cloud ? "通义千问 + 译例检索" : "本地 M2M100";
    try {
      res = redis.opsForValue().get(key);
    } catch (Exception ignored) {
    }
    boolean cached = res != null;
    if (res == null && cloud)
      try {
        res = qwen.translate(input, src, dst, terms, refs);
      } catch (Exception ignored) {
        engine = "本地 M2M100（云端回退）";
      }
    if (res == null) res = local(input, src, dst, terms);
    if (res == null || res.isBlank()) throw new IllegalStateException("未生成有效译文，未扣点。");
    if (!cached && !engine.contains("回退"))
      try {
        redis.opsForValue().set(key, res, Duration.ofMinutes(30));
      } catch (Exception ignored) {
      }
    return new Line(res, engine, match, refs, check(input, res, dst, terms), cached);
  }

  Result translate(Query q, String kind) {
    String text = q.text() == null ? "" : q.text().strip();
    if (text.isEmpty() || text.length() > 2000 || text.chars().noneMatch(Character::isLetter))
      throw new IllegalArgumentException("请输入 1 至 2000 字的待翻译文本。");
    String src = "auto".equals(q.src()) ? detect(text) : q.src();
    languages(src, q.dst());
    int n = cost(text);
    if (ledger.account().balance() < n) throw new IllegalArgumentException("剩余点数不足。");
    var line = line(text, src, q.dst(), q.cloud() && qwen.ready(), memory.terms());
    var e =
        new Entry(
            UUID.randomUUID().toString(),
            kind,
            src,
            q.dst(),
            text,
            line.output(),
            line.engine(),
            n,
            System.currentTimeMillis(),
            line.issues());
    ledger.commit(e);
    return new Result(e, ledger.account().balance(), line.matches(), line.refs(), line.cached());
  }

  Download document(byte[] file, String ext, String src, String dst) {
    if (!Set.of("docx", "xlsx", "pdf").contains(ext) || file.length == 0)
      throw new IllegalArgumentException("请选择 PDF、DOCX 或 XLSX 文件。");
    var blocks =
        LocalModel.list(model.call(Map.of("op", "read", "file", file, "ext", ext)).path("texts"));
    String document = String.join("\n", blocks);
    if ("auto".equals(src)) src = detect(document);
    languages(src, dst);
    int n = cost(document);
    if (ledger.account().balance() < n) throw new IllegalArgumentException("剩余点数不足，未处理文件。");
    var glossary = memory.terms();
    List<String> output = new ArrayList<>();
    int warnings = 0;
    for (String t : blocks) {
      if (t.chars().noneMatch(Character::isLetter)) {
        output.add(t);
        continue;
      }
      var l = line(t, src, dst, false, glossary);
      output.add(l.output());
      if (!l.issues().isBlank()) warnings++;
    }
    byte[] bytes =
        Base64.getDecoder()
            .decode(
                model
                    .call(Map.of("op", "save", "file", file, "ext", ext, "translated", output))
                    .path("file")
                    .asText());
    if (bytes.length == 0) throw new IllegalStateException("导出失败，未扣点。");
    ledger.commit(
        new Entry(
            UUID.randomUUID().toString(),
            "文档",
            src,
            dst,
            ext.toUpperCase() + " · " + blocks.size() + " 个文本块",
            "已生成译文文件",
            "本地 M2M100",
            n,
            System.currentTimeMillis(),
            warnings == 0 ? "" : warnings + " 处需复核"));
    return new Download(bytes, n, blocks.size(), ledger.account().balance(), warnings);
  }
}
