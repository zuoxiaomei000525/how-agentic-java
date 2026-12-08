public class Ledger {
  public static com.howagentic.chapter06.exp65.contract.Ledger build(java.util.List<com.howagentic.chapter06.exp65.contract.Row> events) {
    java.util.Map<String, com.howagentic.chapter06.exp65.contract.Row> latest = new java.util.LinkedHashMap<>();
    for (com.howagentic.chapter06.exp65.contract.Row e : events) {
      latest.put(e.orderId(), e);
    }
    return new com.howagentic.chapter06.exp65.contract.Ledger(
      new java.util.ArrayList<>(latest.values()), java.util.List.of());
  }
}
