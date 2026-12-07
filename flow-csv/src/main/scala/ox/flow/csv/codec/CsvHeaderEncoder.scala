package ox.flow.csv.codec

/** Encodes a header into the cells a backend writes.
  *
  * Its own type rather than a [[CsvRowEncoder]] over the names: a header is not a record of the target's shape, so what
  * turns one into cells is not what turns a row into them. Both land on the same cells, since the backend writes a header
  * exactly as it writes a first record.
  */
trait CsvHeaderEncoder[-In, +Out]:
  def encode(in: In): Out
