import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.regex.Pattern;

final class StudentWorker {

    private static final Pattern AMOUNT = Pattern.compile("[0-9]+");

    static int partition(String category, int partitions) {
        return Math.floorMod(category.hashCode(), partitions);
    }

    static void map(Broker.Chunk chunk, int partitions, int level, Broker broker) throws Exception {
        Map<String, Long> sums = new HashMap<>();
        for (String row : chunk.rows()) {
            String[] fields = row.split(",", -1);
            if (fields.length != 4 || fields[0].isBlank() || fields[1].isBlank()
                    || !AMOUNT.matcher(fields[2]).matches()) {
                broker.dlq(row);
                continue;
            }

            long amount;
            try {
                amount = Long.parseLong(fields[2]);
            } catch (NumberFormatException overflow) {
                broker.dlq(row);
                continue;
            }

            String status = fields[3];
            if (status.equals("PENDING") || status.equals("CANCELLED")) {
                continue;
            }
            if (!status.equals("PAID")) {
                broker.dlq(row);
                continue;
            }

            String category = fields[1];
            if (level == 1) {
                String key = chunk.id() + ":" + fields[0];
                broker.append(partition(category, partitions), key, category, amount);
            } else {
                sums.merge(category, amount, Long::sum);
            }
        }

        for (var entry : sums.entrySet()) {
            String category = entry.getKey();
            String key = chunk.id() + ":" + category;
            broker.append(partition(category, partitions), key, category, entry.getValue());
        }
        broker.ack(chunk.tag());
    }

    static void reduce(int partition, int level, Broker broker) throws Exception {
        int offset = broker.offset(partition);
        Map<String, Long> totals = new HashMap<>();
        HashSet<String> seen = new HashSet<>();
        while (true) {
            Broker.Batch batch = broker.read(partition, offset, 100);
            if (batch.state() == Broker.State.EOF) {
                break;
            }
            if (batch.state() == Broker.State.WAIT) {
                Thread.sleep(5);
                continue;
            }

            for (Broker.Record record : batch.records()) {
                if (level != 4 || seen.add(record.key())) {
                    totals.merge(record.category(), record.value(), Long::sum);
                }
                // Дубликат тоже занимает позицию в журнале.
                offset = record.offset() + 1;
            }
            broker.commit(partition, offset);
        }

        for (var entry : totals.entrySet()) {
            if (entry.getValue() != 0) {
                broker.result(partition, entry.getKey(), entry.getValue());
            }
        }
    }
}
