public class Normalizer {
  public static com.howagentic.chapter06.exp65.contract.Row normalize(com.howagentic.chapter06.exp65.contract.RawRow row) {
    return new com.howagentic.chapter06.exp65.contract.Row(
      row.orderId(),
      (int) row.version(),
      (int) (Double.parseDouble(row.amount()) * 100),
      row.status());
  }
}
