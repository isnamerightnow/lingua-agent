package cn.lingua;

import java.time.Duration;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

record Plan(String name, int days, int credits, int price) {}

record Order(
    String id,
    String plan,
    int days,
    int credits,
    int price,
    String status,
    long created,
    long paid) {}

record Wallet(int balance, String plan, long expires) {}

record Change(int amount, String note, long created) {}

record Entry(
    String id,
    String kind,
    String src,
    String dst,
    String original,
    String translated,
    String engine,
    int cost,
    long created,
    String issues) {}

@Service
class Ledger {
  static final List<Plan> PLANS =
      List.of(
          new Plan("月度会员", 30, 5000, 29),
          new Plan("季度会员", 90, 16000, 79),
          new Plan("年度会员", 365, 70000, 269));
  private final JdbcTemplate db;

  Ledger(JdbcTemplate db) {
    this.db = db;
  }

  Wallet account() {
    return db.queryForObject(
        "select * from wallet where id=1",
        (r, i) ->
            new Wallet(
                r.getInt("balance"),
                r.getLong("expires") > 0 && r.getLong("expires") < System.currentTimeMillis()
                    ? "会员已到期"
                    : r.getString("planname"),
                r.getLong("expires")));
  }

  private Order order(String id) {
    var list = orders(" where id=?", id);
    if (list.isEmpty()) throw new IllegalArgumentException("未找到对应订单。");
    return list.getFirst();
  }

  private List<Order> orders(String suffix, Object... params) {
    return db.query(
        "select * from purchases" + suffix,
        (r, i) ->
            new Order(
                r.getString("id"),
                r.getString("planname"),
                r.getInt("duration_days"),
                r.getInt("credits"),
                r.getInt("price"),
                r.getString("status"),
                r.getLong("created"),
                r.getLong("paid")),
        params);
  }

  Map<String, Object> overview() {
    return Map.of(
        "wallet",
        account(),
        "plans",
        PLANS,
        "orders",
        orders(" order by created desc limit 40"),
        "changes",
        db.query(
            "select * from movements order by id desc limit 12",
            (r, i) ->
                new Change(r.getInt("change_amt"), r.getString("note"), r.getLong("created"))));
  }

  @Transactional
  public Order create(int index) {
    if (index < 0 || index >= PLANS.size()) throw new IllegalArgumentException("请选择会员方案。");
    Plan p = PLANS.get(index);
    String id = "LT" + UUID.randomUUID().toString().replace("-", "").substring(0, 18);
    db.update(
        "insert into purchases values(?,?,?,?,?,'pending',?,NULL)",
        id,
        p.name(),
        p.days(),
        p.credits(),
        p.price(),
        System.currentTimeMillis());
    return order(id);
  }

  @Transactional
  public Order settle(String id, boolean pay) {
    long now = System.currentTimeMillis();
    int n =
        db.update(
            "update purchases set status=?, paid=? where id=? and status='pending'",
            pay ? "paid" : "cancelled",
            pay ? now : null,
            id);
    Order o = order(id);
    if (n == 1 && pay) {
      db.update(
          "update wallet set balance=balance+?, planname=?, expires=greatest(expires,?)+? where"
              + " id=1",
          o.credits(),
          o.plan(),
          now,
          Duration.ofDays(o.days()).toMillis());
      db.update(
          "insert into movements(change_amt,note,created) values(?,?,?)",
          o.credits(),
          o.plan() + " · 模拟到账",
          now);
    }
    return o;
  }

  @Transactional
  public void commit(Entry e) {
    if (e.cost() <= 0
        || db.update(
                "update wallet set balance=balance-? where id=1 and balance>=?", e.cost(), e.cost())
            != 1) throw new IllegalArgumentException("剩余点数不足，可在会员中心模拟充值。");
    db.update(
        "insert into translations values(?,?,?,?,?,?,?,?,?,?)",
        e.id(),
        e.kind(),
        e.src(),
        e.dst(),
        e.original(),
        e.translated(),
        e.engine(),
        e.cost(),
        e.created(),
        e.issues());
    db.update(
        "insert into movements(change_amt,note,created) values(?,?,?)",
        -e.cost(),
        e.kind() + " · " + e.src() + " → " + e.dst(),
        e.created());
  }

  List<Entry> history() {
    return db.query(
        "select * from translations order by created desc limit 35",
        (r, i) ->
            new Entry(
                r.getString("id"),
                r.getString("kind"),
                r.getString("src"),
                r.getString("dst"),
                r.getString("original"),
                r.getString("translated"),
                r.getString("engine"),
                r.getInt("cost"),
                r.getLong("created"),
                r.getString("issues")));
  }

  void delete(String id) {
    db.update("delete from translations where id=?", id);
  }
}
