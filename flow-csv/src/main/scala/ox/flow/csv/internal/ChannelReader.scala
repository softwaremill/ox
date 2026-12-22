package ox.flow.csv.internal

import ox.channels.{ChannelClosed, Source}

import java.io.Reader

/** Reads the text elements received from `ch` as one continuous stream of characters. */
private[csv] class ChannelReader(ch: Source[String]) extends Reader:
  private var buffer = ""
  private var position = 0

  override def read(cbuf: Array[Char], off: Int, len: Int): Int =
    while position == buffer.length do
      ch.receiveOrClosed() match
        case ChannelClosed.Done     => return -1
        case e: ChannelClosed.Error => throw e.toThrowable
        case s: String              =>
          buffer = s
          position = 0
    end while
    val n = math.min(len, buffer.length - position)
    buffer.getChars(position, position + n, cbuf, off)
    position += n
    n
  end read

  // the channel is owned by the scope that created it
  override def close(): Unit = ()
end ChannelReader
