package cn.lingua;

import com.fasterxml.jackson.databind.*;
import jakarta.annotation.PreDestroy;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
class LocalModel {
  private final ObjectMapper json;
  private final String python, worker;
  private Process process;
  private BufferedReader from;
  private BufferedWriter to;

  LocalModel(
      ObjectMapper json,
      @Value("${lingua.python}") String python,
      @Value("${lingua.worker}") String worker) {
    this.json = json;
    this.python = python;
    this.worker = worker;
  }

  private void start() throws IOException {
    var pb = new ProcessBuilder(python, "-u", worker);
    for (String key : List.of("DASHSCOPE_API_KEY", "LINGUA_PASS", "JUHE_WEATHER_KEY"))
      pb.environment().remove(key);
    process = pb.redirectError(ProcessBuilder.Redirect.INHERIT).start();
    from = process.inputReader(StandardCharsets.UTF_8);
    to = process.outputWriter(StandardCharsets.UTF_8);
  }

  synchronized JsonNode call(Map<String, ?> command) {
    try {
      if (process == null || !process.isAlive()) start();
      to.write(json.writeValueAsString(command));
      to.newLine();
      to.flush();
      final BufferedReader reader = from;
      FutureTask<String> read = new FutureTask<>(reader::readLine);
      Thread.startVirtualThread(read);
      var output = read.get(110, TimeUnit.SECONDS);
      if (output == null) throw new EOFException();
      var result = json.readTree(output);
      if (result.has("error")) throw new IllegalArgumentException(result.get("error").asText());
      return result;
    } catch (IllegalArgumentException e) {
      throw e;
    } catch (Exception e) {
      close();
      throw new IllegalStateException("本地翻译引擎暂时不可用，请确认模型与 Python 环境已就绪。");
    }
  }

  List<String> translate(List<String> texts, String src, String dst) {
    return list(
        call(Map.of("op", "text", "src", src, "dst", dst, "texts", texts)).path("translated"));
  }

  static List<String> list(JsonNode node) {
    List<String> texts = new ArrayList<>();
    node.forEach(v -> texts.add(v.asText()));
    return texts;
  }

  @PreDestroy
  synchronized void close() {
    if (process != null) process.destroyForcibly();
    process = null;
  }
}
