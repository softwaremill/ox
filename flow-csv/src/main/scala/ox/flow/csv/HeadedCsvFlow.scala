package ox.flow.csv

import ox.flow.Flow

/** A flow of CSV data rows of type `D`, preceded by a header of type `H`.
  *
  * Running it parses the header, and then hands over the header and the rows to [[runWithHeader]]. When it's the result of parsing, the
  * rows are read from the same parser: they can be run only once, and only within the function passed to [[runWithHeader]].
  */
opaque type HeadedCsvFlow[+H, +D] = Flow[(H, Flow[D])]

object HeadedCsvFlow:
  def apply[H, D](header: H, rows: Flow[D]): HeadedCsvFlow[H, D] = Flow.fromValues((header, rows))

  private[csv] def fromFlow[H, D](flow: Flow[(H, Flow[D])]): HeadedCsvFlow[H, D] = flow

  extension [H, D](flow: HeadedCsvFlow[H, D])
    /** Runs the flow, passing the header and the rows to `f`. Returns `None` if the input is empty, so that there's no header. */
    def runWithHeader[U](f: (H, Flow[D]) => U): Option[U] = flow.map(f.tupled).runLastOption()

    def mapRows[D2](f: D => D2): HeadedCsvFlow[H, D2] = flow.map((header, rows) => (header, rows.map(f)))

    def mapHeader[H2](f: H => H2): HeadedCsvFlow[H2, D] = flow.map((header, rows) => (f(header), rows))

    /** The rows, without the header. */
    def dropHeader: Flow[D] = flow.flatMap((_, rows) => rows)

    private[csv] def toFlow: Flow[(H, Flow[D])] = flow
  end extension
end HeadedCsvFlow
