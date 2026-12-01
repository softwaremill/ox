package ox.fray.window

import org.pastalab.fray.core.ThreadContext
import org.pastalab.fray.core.concurrency.operations.{MemoryOperation, RacingOperation}
import org.pastalab.fray.core.randomness.{ControlledRandom, Randomness}
import org.pastalab.fray.core.scheduler.{POSScheduler, Scheduler}

import scala.collection.mutable
import scala.jdk.CollectionConverters.*

/** A candidate non-atomic multi-read: thread `t` reads location x at site `p`, then location y at site `c`; thread `u` writes x at site
  * `r` (its `occ`-th write there). Sites are Fray's 2-frame stack hashes; threads are Fray thread indexes.
  */
final case class Target(t: Int, p: Int, c: Int, u: Int, r: Int, occ: Int)

final case class Ev(step: Int, thread: Int, res: Int, write: Boolean, site: Int, occ: Int)

/** State shared by all iterations: what was learned from earlier traces. */
final class Learned(seed: Long, val blanketCas: Boolean = true, val planProb: Double = 0.7):
  val rng = new java.util.Random(seed)
  val targets = mutable.LinkedHashMap[Target, Int]() // -> number of tries
  val casSites = mutable.HashSet[(Int, Int)]() // (thread, site) of read-then-write windows, where another thread wrote the location
  val siteNames = mutable.HashMap[Int, String]()
  var iterations = 0
  val reached = new Array[Int](5)
  var last: Option[Target] = None
  var lastPhase = -1
  var current: Option[Target] = None
  var currentPhase = -1
  var currentStatic = false
  var steps = 0L

  def name(site: Int): String = siteNames.getOrElse(site, site.toString)
  def show(t: Target): String = s"T=${t.t} reads [${name(t.p)}] then [${name(t.c)}]; U=${t.u} writes at [${name(t.r)}] #${t.occ}"
  def stats: String =
    s"iterations=$iterations steps/iter=${steps / math.max(1, iterations)} targets=${targets.size} casSites=${casSites.size} " +
      s"reached(approach,drain,toWindow,frozen,burst)=${reached.mkString(",")}"

/** Generic scheduler: (A) makes CASes fail, by holding a thread between its read and write of a location until another thread writes
  * it; (B) picks one [[Target]] per iteration, and tries to place u's write to x, and then any write to y, between t's two reads.
  */
class WindowScheduler(learned: Learned, baseRand: Randomness) extends Scheduler(new ControlledRandom()):
  import learned.rng

  private val pos = new POSScheduler(baseRand)
  private val trace = mutable.ArrayBuffer[Ev]()
  private val rwWindows = mutable.ArrayBuffer[Ev]()
  private val started = mutable.HashMap[Int, Int]()
  private val lastMem = mutable.HashMap[Int, Ev]()
  private val lastAcc = mutable.HashMap[(Int, Int), Boolean]() // (thread, location) -> was the last access a write
  private val writes = mutable.HashMap[(Int, Int), Int]() // (thread, site) -> executed writes
  private var step = 0

  private case class CasHold(thread: Int, res: Int, since: Int)
  private var casHolds = List.empty[CasHold] // most recent first
  private val casDecided = new java.util.IdentityHashMap[AnyRef, AnyRef]()

  private val target: Option[Target] =
    if learned.targets.isEmpty || rng.nextDouble() >= learned.planProb then None
    else
      val min = learned.targets.values.min
      val candidates = learned.targets.collect { case (t, n) if n == min => t }.toVector
      val t = candidates(rng.nextInt(candidates.size))
      learned.targets(t) = min + 1
      Some(t)
  // 0: approach (t has the lowest priority, until u is about to write x); 1: drain (others run until they can't);
  // 2: t runs until it has read x and is about to read y; 3: t frozen, u writes x, others run until a write to y; 4: t runs
  private var phase = if target.isDefined then 0 else -1
  private var maxPhase = phase
  private var phaseSince = 0
  private var uRes = 0
  private var yRes = 0
  private var uDone = false
  private var burstLeft = 0
  private var passedOver = 0 // steps in which the low-priority thread could run, but didn't; bounded, as others might spin waiting for it
  private val staticBase = target.isEmpty && rng.nextBoolean()
  private val staticPrio = mutable.HashMap[Int, Double]()
  learned.current = target
  learned.currentPhase = phase
  learned.currentStatic = staticBase

  private def mem(t: ThreadContext): Option[MemoryOperation] = t.getPendingOperation match
    case m: MemoryOperation => Some(m)
    case _                  => None
  private def isWrite(m: MemoryOperation) = m.toString.endsWith("MEMORY_WRITE")

  private def setPhase(p: Int): Unit =
    phase = p
    if p > learned.currentPhase then learned.currentPhase = p
    phaseSince = step
    if p > maxPhase then maxPhase = p

  private var streakOf = -1
  private var streak = 0
  // static priorities, but a thread which wins 300 times in a row is demoted: it might be spinning, waiting for another thread
  private def byStatic(ts: List[ThreadContext]): ThreadContext =
    val t = ts.maxBy(t => staticPrio.getOrElseUpdate(t.getIndex, rng.nextDouble()))
    if ts.size > 1 then
      if t.getIndex == streakOf then streak += 1
      else
        streakOf = t.getIndex
        streak = 1
      if streak > 300 then
        staticPrio(t.getIndex) = staticPrio.values.min - 1
        streak = 0
    t
  private def byPos(ts: List[ThreadContext], all: java.util.Collection[ThreadContext]): ThreadContext =
    if ts.size == 1 then ts.head else pos.scheduleNextOperation(ts.asJava, all)

  private def decide(run: List[ThreadContext], all: java.util.Collection[ThreadContext]): ThreadContext =
    val byIdx = run.map(t => t.getIndex -> t).toMap
    target match
      case Some(tg) if phase >= 0 =>
        if phase == 0 then
          byIdx.get(tg.u).flatMap(mem) match
            case Some(m) if isWrite(m) && m.getStackTraceHash == tg.r && writes.getOrElse((tg.u, tg.r), 0) + 1 == tg.occ =>
              uRes = m.getResource
              casHolds = Nil
              setPhase(1)
            case _ => ()
        if phase == 1 then
          val eligible = run.filter(t => t.getIndex != tg.u && t.getIndex != tg.t)
          if eligible.isEmpty || step - phaseSince > 2000 then setPhase(2) else return byPos(eligible, all)
        if phase == 2 then
          byIdx.get(tg.t) match
            case None                                  => setPhase(-1)
            case Some(_) if step - phaseSince > 300    => setPhase(-1)
            case Some(t) =>
              val atWindow = mem(t).exists(m =>
                !isWrite(m) && m.getStackTraceHash == tg.c && m.getResource != uRes &&
                  lastMem.get(tg.t).exists(e => !e.write && e.res == uRes && e.site == tg.p)
              )
              if atWindow then
                yRes = mem(t).get.getResource
                setPhase(3)
              else return t
        if phase == 3 then
          if !uDone then
            uDone = true
            byIdx.get(tg.u) match
              case Some(u) => return u
              case None    => setPhase(-1)
          else
            val eligible = run.filter(_.getIndex != tg.t)
            if eligible.isEmpty || step - phaseSince > 1000 then setPhase(-1) else return byStatic(eligible)
        if phase == 4 then
          byIdx.get(tg.t) match
            case Some(t) if burstLeft > 0 =>
              burstLeft -= 1
              return t
            case _ => setPhase(-1)
      case _ => ()

    // no plan, or the plan is in the approach phase: blanket CAS holds over the base scheduler
    val low = if phase == 0 then target.map(_.t) else None
    if learned.blanketCas then
      for t <- run; m <- mem(t) if !low.contains(t.getIndex) && isWrite(m) && !casDecided.containsKey(m) do
        casDecided.put(m, m)
        val idx = t.getIndex
        if lastAcc.get((idx, m.getResource)).contains(false) && learned.casSites((idx, m.getStackTraceHash)) && rng.nextBoolean() then
          casHolds ::= CasHold(idx, m.getResource, step)
    casHolds = casHolds.filter(h => step - h.since <= 200 && byIdx.contains(h.thread))
    val held = casHolds.map(_.thread).toSet
    if low.exists(byIdx.contains) then
      passedOver += 1
      if passedOver > 1500 then setPhase(-1)
    val eligible = run.filter(t => !held(t.getIndex) && (phase != 0 || !low.contains(t.getIndex)))
    if eligible.nonEmpty then if staticBase then byStatic(eligible) else byPos(eligible, all)
    else
      casHolds match
        case h :: rest =>
          casHolds = rest
          byIdx(h.thread)
        case Nil => run.head // only the low-priority thread is left

  private def executed(picked: ThreadContext): Unit =
    val idx = picked.getIndex
    started.getOrElseUpdate(idx, step)
    casHolds = casHolds.filterNot(_.thread == idx)
    mem(picked).foreach: m =>
      val w = isWrite(m)
      val res = m.getResource
      val site = m.getStackTraceHash
      val o = if w then
        val n = writes.getOrElse((idx, site), 0) + 1
        writes((idx, site)) = n
        n
      else 0
      val ev = Ev(step, idx, res, w, site, o)
      trace += ev
      if w && lastAcc.get((idx, res)).contains(false) then rwWindows += ev
      lastMem(idx) = ev
      lastAcc((idx, res)) = w
      if w then casHolds = casHolds.filterNot(h => h.res == res && h.thread != idx)
      if phase == 3 && w && res == yRes && target.exists(_.t != idx) then
        burstLeft = 8
        setPhase(4)
      if !learned.siteNames.contains(site) then
        val fs = picked.getThread.getStackTrace.toList.dropWhile(!_.getClassName.startsWith("org.pastalab")).dropWhile(_.getClassName.startsWith("org.pastalab"))
        learned.siteNames(site) = fs.take(2).map(f => s"${f.getClassName.split('.').last}.${f.getMethodName}:${f.getLineNumber}").mkString(" < ")

  override def scheduleNextOperation(threads: java.util.List[ThreadContext], allThreads: java.util.Collection[ThreadContext]): ThreadContext =
    if step == 0 then RacingOperation.Companion.setResolveRacingOperationStackTraceHash(true)
    val picked = decide(threads.asScala.toList, allThreads)
    executed(picked)
    step += 1
    picked

  private def learn(): Unit =
    val writesByRes = trace.filter(_.write).groupBy(_.res)
    def remoteWrites(res: Int, thread: Int) =
      writesByRes.getOrElse(res, Nil).filter(w => w.thread != thread && w.step > started.getOrElse(thread, 0))
    for ev <- rwWindows if remoteWrites(ev.res, ev.thread).nonEmpty do learned.casSites += ((ev.thread, ev.site))
    for (thread, evs) <- trace.groupBy(_.thread); pair <- evs.sliding(2) if pair.size == 2 do
      val a = pair(0)
      val b = pair(1)
      if !a.write && !b.write && a.res != b.res && remoteWrites(b.res, thread).nonEmpty then
        for w <- remoteWrites(a.res, thread) if w.occ <= 4 do learned.targets.getOrElseUpdate(Target(thread, a.site, b.site, w.thread, w.site, w.occ), 0)
    learned.iterations += 1
    learned.steps += step
    for p <- 0 to maxPhase do learned.reached(p) += 1
    learned.last = target
    learned.lastPhase = maxPhase
    if learned.iterations % 2000 == 0 then println(s"GEN ${learned.stats}")

  override def nextIteration(randomness: Randomness): Scheduler =
    learn()
    new WindowScheduler(learned, randomness)

