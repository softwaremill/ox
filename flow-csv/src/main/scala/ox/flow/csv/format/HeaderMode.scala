package ox.flow.csv.format

import ox.flow.csv.{HeadedCsvFlow, DataOnlyCsvFlow, UndecidedCsvFlow}

/** What a dialect says about its first record, and so which shape a parse of it yields.
  *
  * A setting, not a decoder: a parse knows no codecs, so this only decides what becomes of record zero and what the caller
  * is handed. Recognising a header - asking whether those cells look like names rather than data - is the caller's own work,
  * done on the parsed shape with ordinary functions, which is why nothing here guesses.
  *
  * `Shape` is what the parse returns. [[ForceHeader]] is the only one that hands the first record back separately; the two
  * headless modes differ in what they do with it, which no type can carry, so each is asked for by name.
  */
enum HeaderMode[Shape[+_]]:
  /** The first record is the column names, whatever they look like.
    *
    * It is split off and handed back beside the records, so the caller can read it - match names against a target, build a
    * decoder from it, or ignore it. That is where a recognition of one's own belongs.
    */
  case ForceHeader extends HeaderMode[[d] =>> HeadedCsvFlow[d, d]]

  /** The first record is data, whatever it looks like: nothing is split off and every record is a row. */
  case ForceData extends HeaderMode[DataOnlyCsvFlow]

  /** The first record is dropped.
    *
    * The same shape as [[ForceData]] and not the same behaviour: a dialect that writes names the caller has no use for
    * leaves a row that is not data, and discarding it here saves a `drop(1)` that would be easy to forget. What comes back
    * is the records alone, as with `ForceData`, because a dropped record is not one the caller can be handed.
    */
  case DropFirstLine extends HeaderMode[DataOnlyCsvFlow]

  /** The dialect does not say: the caller does.
    *
    * The usual case, since a dialect describes how a tool writes cells and not whether whoever ran it asked for a header.
    * The parse yields [[ox.flow.csv.UndecidedCsvFlow]], which has to be resolved before it can be read.
    */
  case Undecided extends HeaderMode[[d] =>> UndecidedCsvFlow[d]]
end HeaderMode
object HeaderMode:
  type ForceHeader = ForceHeader.type

  type ForceData = ForceData.type

  type DropFirstLine = DropFirstLine.type

  type Undecided = Undecided.type
end HeaderMode
