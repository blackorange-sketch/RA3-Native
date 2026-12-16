#pragma once
// Decides whether holding the game's frame limiter (kernel32.cpp, limiterHold) does harm. It does when the limiter
// catches up on a schedule of its own: held frames with quick frames that skip the wait in between (a burst).
// Menus, videos and loading screens do not wait for hundreds of frames in a row, and a slow frame has nothing to
// wait for; neither says anything about the hold. (A log: 171 frames held, 129 not, around loading a save, turned
// the hold off for the whole battle that followed.)
#include <cstdint>
struct HoldJudge
{
	static constexpr int kRun = 10;       // a longer row of frames without a wait is a menu or a load
	static constexpr int kJudged = 300;   // held + skipped frames per verdict
	static constexpr int kOff = 900;      // frames without the hold before it is tried again
	int held = 0, skips = 0, run = 0, runQuick = 0, bad = 0, off = 0, offs = 0;
	enum Event { None, TurnedOff, TurnedOn };
	// one finished frame: waited in the limiter or not, its time, the period held to
	Event frame(bool waited, int64_t ns, int64_t period)
	{
		if (off)
		{
			if (offs < 4 && --off == 0) return TurnedOn;   // four tries, then it stays off
			return None;
		}
		if (!waited)
		{
			run++;
			if (ns < period * 95 / 100) runQuick++;
			return None;
		}
		held++;
		if (run <= kRun) skips += runQuick;
		run = runQuick = 0;
		if (held + skips < kJudged) return None;
		bad = skips > kJudged * 3 / 10 ? bad + 1 : 0;
		held = skips = 0;
		if (bad < 2) return None;
		bad = 0; off = kOff; offs++;
		return TurnedOff;
	}
};
