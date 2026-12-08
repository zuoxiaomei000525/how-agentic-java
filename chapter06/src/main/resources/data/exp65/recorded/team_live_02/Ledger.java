public class Ledger {
  public static com.howagentic.chapter06.exp65.contract.Ledger build(java.util.List<com.howagentic.chapter06.exp65.contract.Row> events) {
    java.util.Map<String, java.util.List<com.howagentic.chapter06.exp65.contract.Row>> byId =
        new java.util.TreeMap<>();
    for (com.howagentic.chapter06.exp65.contract.Row e : events) {
      java.util.List<com.howagentic.chapter06.exp65.contract.Row> same =
          byId.computeIfAbsent(e.orderId(), k -> new java.util.ArrayList<>());
      if (same.isEmpty() || e.version() > same.get(0).version()) {
        same.clear();
        same.add(e);
      } else if (e.version() == same.get(0).version()) {
        same.add(e);
      }
    }
    java.util.List<com.howagentic.chapter06.exp65.contract.Row> orders = new java.util.ArrayList<>();
    java.util.List<String> conflicts = new java.util.ArrayList<>();
    for (java.util.Map.Entry<String, java.util.List<com.howagentic.chapter06.exp65.contract.Row>> entry : byId.entrySet()) {
      java.util.Set<com.howagentic.chapter06.exp65.contract.Row> unique =
          new java.util.LinkedHashSet<>(entry.getValue());
      if (unique.size() == 1) {
        com.howagentic.chapter06.exp65.contract.Row e = unique.iterator().next();
        orders.add(new com.howagentic.chapter06.exp65.contract.Row(
            e.orderId(), e.version(), e.amountCents(), e.status()));
      } else {
        conflicts.add(entry.getKey());
      }
    }
    return new com.howagentic.chapter06.exp65.contract.Ledger(orders, conflicts);
  }
}
