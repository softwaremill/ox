package ox.flow.csv.format

import ox.flow.csv.codec.{CsvRowDecoder, NullT}
import ox.flow.csv.codec.NullT.{asString, isNullCell}
import ox.flow.csv.{Header, HeaderLike}
import ox.flow.csv.format.internal.macros.fieldLabels

import scala.deriving.Mirror.ProductOf
import scala.util.control.NonFatal

/** Decides how to treat a file's first record (after potential comments).
  *
  * Invariant in `Out` on purpose. `Out` is not only what [[decode]] returns, it is how a format picks the shape it parses to, so the
  * three cases have to be told apart exactly: covariance would make a mode with `Out = Header` match a query for the union too, and
  * one with `Out = Nothing` match every query, each classified by whichever test happened to run first.
  */
trait HeaderDecoderShape[T,Out<: HeaderLike | T]
type DataOnly[T] = HeaderDecoderShape[T, T]
type HeaderOnly[T] = HeaderDecoderShape[Header, Header]
type DataOrHeader[T] = HeaderDecoderShape[Header, T | Header]
type DataOrHeaderComment[T] = HeaderDecoderShape[HeaderLike, T | HeaderLike]

trait HeaderDecoder[-In, +Out[T] <: HeaderLike | T]
trait justdata[-In] extends HeaderDecoder[In, [T] =>> T]
trait justheader[-In] extends HeaderDecoder[In, [T] =>> HeaderLike]
/** @param cells
    *   the first record's raw cells, `null` where the format's null string matched if any.
    */

object HeaderMode:

  /** The first record is data, whatever it looks like - the shape `ForceData` parses to.
    *
    * Its own type, not just an instance, so a format that never has a header can ask for exactly this and no other.
    */
  final class ForceData[T] private () extends HeaderMode[T, T]:
    def decode(cells: IArray[String | NullT], decodeRow: IArray[String | NullT] => T): T = decodeRow(cells)

  object ForceData:
    given [T] => ForceData[T] = ForceData[T]()

  /** The first record is the header, even where it would have parsed as data - the shape `ForceHeaderSized` parses to.
    *
    * A header is as wide as the record it came from. Where `size` says otherwise it is squared to that instead, which is what a
    * decoder that knows `T`'s arity asks for: a header then has a name per field whatever the file holds. `T` itself is not
    * consulted, so a parse into something with no arity - a union carrying failures, a sum type - has a header all the same.
    */
  final class ForceHeaderSized[T] @scala.annotation.publicInBinary private (size: Option[Int]) extends HeaderMode[T, Header]:
    def decode(cells: IArray[String | NullT], decodeRow: IArray[String | NullT] => T): Header =
      val names: IArray[String] = cells.map(c => if c.isNullCell then "" else c.asString)
      Header(size.fold(names.toSeq)(n => names.padTo(n, "").take(n).toSeq))

  /** The fallback for a `T` with no product shape, below [[ForceHeaderSized.fromProduct]] in priority. */
  sealed trait LowPriorityForceHeaderSized:
    given ofAnyWidth: [T] => ForceHeaderSized[T] = ForceHeaderSized.ofRecordWidth[T]

  object ForceHeaderSized extends LowPriorityForceHeaderSized:
    /** Squared to `T`'s arity where it has one. */
    inline given fromProduct: [T] => (mir: ProductOf[T]) => ForceHeaderSized[T] =
      ForceHeaderSized[T](Some(fieldLabels[T](using mir).length))

    /** As wide as the record, for a `T` with no arity to square to. */
    def ofRecordWidth[T]: ForceHeaderSized[T] = ForceHeaderSized[T](None)

  /** Tries the first record as data and falls back to a header when it does not fit - the shape `DataOrElseHeader` parses to.
    *
    * A non-fatal failure is the signal, so a row that happens to parse as data is data: a header of all-`String` names over an
    * all-`String` `T` is indistinguishable from a data row and is read as one.
    *
    * `probe` is what decides, and it is not the decoder the rows go through. A decoder that answers with its failures rather than
    * throwing them - see [[ox.flow.csv.codec.CsvRowDecoder.attempting]] - would call every first record data, since it never fails;
    * the probe throws, so the question can still be asked. Where the rows' decoder throws anyway the two are the same.
    */
  final class DataOrElseHeader[T] private (asHeader: ForceHeaderSized[T], probe: Option[IArray[String | NullT] => Any])
      extends HeaderMode[T, Header | T]:
    def decode(cells: IArray[String | NullT], decodeRow: IArray[String | NullT] => T): Header | T =
      try
        probe.foreach(_.apply(cells))
        decodeRow(cells)
      catch case NonFatal(_) => asHeader.decode(cells, decodeRow)

  object DataOrElseHeader:
    given [T] => (asHeader: ForceHeaderSized[T]) => DataOrElseHeader[T] = DataOrElseHeader[T](asHeader, None)
    case class Commented[T](comments:Seq[Comment],T)
    
    trait Sink[T]:
      def put(t:T) = ???
    trait StatefulHeaderDecoder[In, E,S,Out ]:
      def decodeheader(in: In)(using s:StateSink[S]): Either[E,Out]
    type CommentedRaw = Commented[Array[String]]
    given dataorelseheader: [In,Out,E,S] => (dataDec: CsvRowDecoder[CommentedRaw,E,Commented[Out]]) => (headerdec: StatefulHeaderDecoder[CommentedRaw,E,S | Out]) = new StatefulHeaderDecoder {
      def decodeheader(commentedRaw: CommentedRaw)(using s:StateSink[S],dataSink:DataSink[Out]): Unit = //cannot fail because header cannot fail
        val dataAttempt = dataDec.decodeRow(commentedRaw) : Either[E,Commented[Out]] //contains comments
        val ret:Right[Nothing,(Option[S],Out)] = if dataAttempt.isRight then Right( dataAttempt.right.get): Right[Nothing, (Commented[Out])] else 
          val headerdec:Either[E,Out] = headerdec.decode(commentedRaw)
          
    }


    // ---------------------------------------------------------------- sketch
    // State is RETURNED, not sunk: every case produces one, so the type forces
    // it. Nothing in Scala (capture checking, separation) can force a sink to
    // have been written to - "may emit" is all they express - so a StateSink
    // would let a row decoder demand an S that was never produced.
    //
    // Data is sunk, because it is 0-or-1: only the branch where the first
    // record turns out to be data puts anything back.
    //
    // The sink carries the RAW record, not a decoded one. That is what lets
    // this work at all: decoding needs S, and S does not exist until this
    // method returns, so the record is handed back undecoded and the format
    // decodes it afterwards with the S now in hand.

    /** A record this decoder looked at and decided it does not own. It returns
      * to the stream at the position it came from, to be decoded as data.
      */
    trait DataSink[-In]:
      def putBack(raw: In): Unit

    trait HeaderDecoder2[-In, +S, +E]:
      /** Reads the first record. Answers with the state the rows decode under,
        * having first put the record back if it was not a header.
        */
      def decodeHeader(raw: In)(using DataSink[In]): Either[E, S]

    /** The first record is a header only if it does not read as data. */
    given dataOrElseHeader2: [In, E, S, T] => (
        dataDec: CsvRowDecoder2[In, Any, E, T],
        headerDec: HeaderDecoder2[In, S, E],
        noHeader: => S
    ) => HeaderDecoder2[In, S, E] =
      new HeaderDecoder2[In, S, E]:
        def decodeHeader(raw: In)(using sink: DataSink[In]): Either[E, S] =
          // `Any` as the state: this probe runs before any state exists, so it
          // may only use a decoder that asks for none
          dataDec.decodeRow(raw, ()) match
            case Right(_) =>
              sink.putBack(raw) // it read as data, so it is data
              Right(noHeader)   // ... and the rows decode under no header
            case Left(_) =>
              headerDec.decodeHeader(raw) // it did not, so try it as a header

    /** Always a header, never data. Fails where the record will not read as one. */
    given forceHeader2: [In, E, S] => (headerDec: HeaderDecoder2[In, S, E])
        => HeaderDecoder2[In, S, E] = headerDec

    /** Never a header: the record is data and the rows decode under `noHeader`. */
    given forceData2: [In, E, S] => (noHeader: => S) => HeaderDecoder2[In, S, E] =
      new HeaderDecoder2[In, S, E]:
        def decodeHeader(raw: In)(using sink: DataSink[In]): Either[E, S] =
          sink.putBack(raw)
          Right(noHeader)

    /** Resumed mid-stream: the header was read before the crash, so the state
      * comes from the caller and no record is consumed.
      */
    def resumed[In, E, S](state: S): HeaderDecoder2[In, S, E] =
      new HeaderDecoder2[In, S, E]:
        def decodeHeader(raw: In)(using sink: DataSink[In]): Either[E, S] =
          sink.putBack(raw)
          Right(state)

    /** The row half: takes the state the header produced, answers one record. */
    trait CsvRowDecoder2[-In, -S, +E, +T]:
      def decodeRow(raw: In, state: S): Either[E, T]

    // What the format does with the two, which is where the ordering shows:
    //
    //   val sink = new DataSink[In] { ... }           // holds 0 or 1 record
    //   val state = headerDec.decodeHeader(first)(using sink)   // S exists now
    //   val head  = sink.taken.map(rowDec.decodeRow(_, state))  // decoded after
    //   head.toList ++ rest.map(rowDec.decodeRow(_, state))
    //
    // -> Flow[Either[E, T]], one element type whichever header decoder was used.
    // ------------------------------------------------------------ end sketch

    /** Decides with `probe` rather than with the rows' own decoder. */
    def probingWith[T](asHeader: ForceHeaderSized[T], probe: IArray[String | NullT] => Any): DataOrElseHeader[T] =
      DataOrElseHeader[T](asHeader, Some(probe))
end HeaderMode
