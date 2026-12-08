public class Normalizer {
  public static com.howagentic.chapter06.exp65.contract.Row normalize(com.howagentic.chapter06.exp65.contract.RawRow row) {
    if (!(row.orderId() instanceof String)) {
      throw new IllegalArgumentException("order_id must be a string");
    }
    String id = row.orderId().strip();
    if (id.isEmpty()) {
      throw new IllegalArgumentException("order_id must be non-empty after trimming");
    }
    Object version = row.version();
    if (!(version instanceof Integer v) || v <= 0) {
      throw new IllegalArgumentException("version must be a positive integer, booleans do not count");
    }
    Object amount = row.amount();
    if (!(amount instanceof String text)) {
      throw new IllegalArgumentException("amount must be a decimal string");
    }
    if (!text.matches("[0-9]+(\\.[0-9]{1,2})?")) {
      throw new IllegalArgumentException("amount has invalid syntax");
    }
    java.math.BigDecimal value = new java.math.BigDecimal(text);
    if (value.compareTo(java.math.BigDecimal.ZERO) < 0
        || value.compareTo(new java.math.BigDecimal("999999.99")) > 0) {
      throw new IllegalArgumentException("amount out of range");
    }
    if (!"paid".equals(row.status()) && !"refunded".equals(row.status())) {
      throw new IllegalArgumentException("status must be paid or refunded");
    }
    long cents = value.movePointRight(2).longValueExact();
    // status 已在上方校验为 paid/refunded，可安全转换为 String。
    return new com.howagentic.chapter06.exp65.contract.Row(id, v, cents, (String) row.status());
  }
}
