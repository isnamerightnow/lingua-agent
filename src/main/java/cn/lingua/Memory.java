package cn.lingua;

import com.fasterxml.jackson.databind.*;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.regex.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

record Term(long id, String src, String dst, String term, String preferred) {}

record Example(String id, String src, String dst, String original, String translated) {}

@Service
class Memory {
  final JdbcTemplate db;
  final ObjectMapper json;
  final boolean enabled;
  volatile boolean online;
  final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
  static final String URL = "http://127.0.0.1:19280/lingua_examples_v1/";

  Memory(JdbcTemplate db, ObjectMapper json, @Value("${lingua.search}") boolean enabled) {
    this.db = db;
    this.json = json;
    this.enabled = enabled;
  }

  List<Term> terms() {
    return db.query(
        "select * from glossary order by char_length(term) desc,id desc",
        (r, i) ->
            new Term(
                r.getLong("id"),
                r.getString("src"),
                r.getString("dst"),
                r.getString("term"),
                r.getString("preferred")));
  }

  void add(Term input) {
    Agent.languages(input.src(), input.dst());
    String term = input.term() == null ? "" : input.term().strip(),
        pref = input.preferred() == null ? "" : input.preferred().strip();
    if (term.isEmpty()
        || pref.isEmpty()
        || term.length() > 60
        || pref.length() > 90
        || term.contains("\n")
        || pref.contains("\n")) throw new IllegalArgumentException("请填写单行原词与指定译法。");
    if (terms().size() >= 300) throw new IllegalArgumentException("本机术语上限为 300 条。");
    if (db.update(
            "insert ignore into glossary(src,dst,term,preferred) values(?,?,?,?)",
            input.src(),
            input.dst(),
            term,
            pref)
        != 1) throw new IllegalArgumentException("该语种方向已有同名术语，请先删除旧条目。");
  }

  void remove(long id) {
    db.update("delete from glossary where id=?", id);
  }

  private JsonNode request(String path, String method, Object data) throws Exception {
    var req =
        HttpRequest.newBuilder(URI.create(URL + path))
            .header("Content-Type", "application/json")
            .timeout(Duration.ofSeconds(4))
            .method(method, HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(data)))
            .build();
    var reply = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
    if (reply.statusCode() / 100 != 2) throw new java.io.IOException();
    return json.readTree(reply.body());
  }

  private List<Example> examples() {
    return db.query(
        "select * from examples order by id limit 200",
        (r, i) ->
            new Example(
                r.getString("id"),
                r.getString("src"),
                r.getString("dst"),
                r.getString("original"),
                r.getString("translated")));
  }

  @EventListener(ApplicationReadyEvent.class)
  void init() {
    if (!enabled) return;
    try {
      for (Example e : examples()) request("_doc/" + e.id() + "?refresh=true", "PUT", e);
      online = true;
    } catch (Exception ignored) {
      online = false;
    }
  }

  List<Example> find(String text, String src, String dst) {
    if (online)
      try {
        var filters =
            List.of(
                Map.of("term", Map.of("src.keyword", src)),
                Map.of("term", Map.of("dst.keyword", dst)));
        var search =
            Map.of(
                "size",
                2,
                "query",
                Map.of(
                    "bool",
                    Map.of("filter", filters, "must", Map.of("match", Map.of("original", text)))));
        var hits = request("_search", "POST", search).path("hits").path("hits");
        var result = new ArrayList<Example>();
        for (var hit : hits) result.add(json.treeToValue(hit.get("_source"), Example.class));
        return result;
      } catch (Exception ignored) {
        online = false;
      }
    return examples().stream()
        .filter(e -> src.equals(e.src()) && dst.equals(e.dst()))
        .filter(e -> overlap(e.original(), text))
        .limit(2)
        .toList();
  }

  static boolean overlap(String a, String b) {
    for (int i = 0; i + 2 <= a.length(); i++) if (b.contains(a.substring(i, i + 2))) return true;
    return false;
  }

  void remember(String id) {
    var es =
        db.query(
            "select * from translations where id=? and kind<>'文档'",
            (r, i) ->
                new Example(
                    id,
                    r.getString("src"),
                    r.getString("dst"),
                    r.getString("original"),
                    r.getString("translated")),
            id);
    if (es.isEmpty()) throw new IllegalArgumentException("请选择已有的文本或对话译文。");
    var e = es.getFirst();
    db.update(
        "insert ignore into examples values(?,?,?,?,?)",
        id,
        e.src(),
        e.dst(),
        e.original(),
        e.translated());
    if (enabled)
      try {
        request("_doc/" + id + "?refresh=true", "PUT", e);
      } catch (Exception ignored) {
        online = false;
      }
  }

  static boolean contains(String t, String needle) {
    return pattern(needle).matcher(t).find();
  }

  static Pattern pattern(String t) {
    return Pattern.compile(
        (t.matches("^[A-Za-z0-9_].*") ? "(?<![A-Za-z0-9_])" : "")
            + Pattern.quote(t)
            + (t.matches(".*[A-Za-z0-9_]$") ? "(?![A-Za-z0-9_])" : ""),
        Pattern.CASE_INSENSITIVE);
  }

  static List<Term> matches(List<Term> terms, String src, String dst, String text) {
    return terms.stream()
        .filter(t -> t.src().equals(src) && t.dst().equals(dst) && contains(text, t.term()))
        .toList();
  }
}
