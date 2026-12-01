package ox.fray.window

import org.pastalab.fray.core.observers.TimelineCoverageType
import org.pastalab.fray.core.randomness.{ControlledRandom, ControlledRandomProvider}
import org.pastalab.fray.junit.plain.FrayInTestLauncher
import org.scalatest.flatspec.AnyFlatSpec
import ox.*
import ox.fray.FrayThreads

import java.util.concurrent.atomic.AtomicBoolean

/** Checks that [[WindowScheduler]] finds https://github.com/softwaremill/ox/issues/552 (not fixed on this branch). Runs only when
  * `FRAY_WINDOW_ITERATIONS` is set. `FRAY_WINDOW_SEED` fixes only the choice of targets, so runs are not reproducible. Finds the bug in
  * about 60% of runs with 20000 iterations.
  */
class WindowSchedulerTest extends AnyFlatSpec:
  it should "find a scope completing while a fork is still running" in:
    val iterations = sys.env.get("FRAY_WINDOW_ITERATIONS")
    assume(iterations.isDefined, "FRAY_WINDOW_ITERATIONS is not set")
    val learned = new Learned(sys.env.get("FRAY_WINDOW_SEED").map(_.toLong).getOrElse(System.nanoTime()))
    val error = intercept[Throwable]:
      FrayInTestLauncher.INSTANCE.launchFray(
        () =>
          setOxThreadFactory(FrayThreads.factory)
          val forkCompleted = new AtomicBoolean(false)
          unsupervised:
            forkUnsupervised:
              try for _ <- 1 to 3 do forkUnsupervised(()).discard
              catch case _: IllegalStateException => () // the scope is shutting down
              forkCompleted.set(true)
            .discard
          assert(forkCompleted.get(), "the scope completed, while a fork was still running")
        ,
        new WindowScheduler(learned, new ControlledRandom()),
        new ControlledRandomProvider(),
        iterations.get.toInt,
        10800,
        false,
        TimelineCoverageType.RESOURCE_ORDERING,
        _ => kotlin.Unit.INSTANCE
      )
    info(s"${error.getMessage}; ${learned.stats}")
    info(s"target: ${learned.current.map(learned.show)}")
