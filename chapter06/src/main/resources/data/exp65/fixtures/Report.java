public class Report {
  public static com.howagentic.chapter06.exp65.contract.Summary summarize(com.howagentic.chapter06.exp65.contract.Ledger ledger) {
    long paid = ledger.orders().stream().filter(r -> "paid".equals(r.status())).count();
    return new com.howagentic.chapter06.exp65.contract.Summary((int) paid, 0, 0L, 0L, 0L, 0);
  }
}
