public class Report {
  public static com.howagentic.chapter06.exp65.contract.Summary summarize(com.howagentic.chapter06.exp65.contract.Ledger ledger) {
    int paid = 0, refunded = 0;
    long paidCents = 0, refundCents = 0;
    for (com.howagentic.chapter06.exp65.contract.Row r : ledger.orders()) {
      if ("paid".equals(r.status())) {
        paid++;
        paidCents += r.amountCents();
      } else if ("refunded".equals(r.status())) {
        refunded++;
        refundCents += r.amountCents();
      }
    }
    return new com.howagentic.chapter06.exp65.contract.Summary(
        paid, refunded, paidCents, refundCents, paidCents - refundCents, ledger.conflicts().size());
  }
}
