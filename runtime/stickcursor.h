#pragma once
// The cursor moved by a gamepad stick: from the deflection (past the dead zone, 0 to 1) to a speed in screen heights
// per second. Straight from the deflection the cursor jumped to its full speed within a frame and overshot what it
// was aimed at. Now the curve is flatter near the centre, the speed builds up over a moment (stopping and slowing
// down stay immediate), and the full speed comes only when the stick is held at its edge.
#include <algorithm>
#include <cmath>
struct StickCursor
{
	struct Resp { float power, edge, fast, tau; };   // the curve; speed at the edge, and when held there; build-up, s
	static Resp resp(int mode)
	{
		if (mode == 0) return {3.0f, 0.5f, 1.0f, 0.12f};    // soft
		if (mode == 2) return {2.0f, 1.25f, 1.25f, 0.f};    // sharp: as it was up to 0.4.3
		return {2.4f, 0.7f, 1.4f, 0.07f};                   // normal
	}
	float vx = 0, vy = 0, held = 0;
	void reset() { vx = vy = held = 0; }
	void step(float x, float y, float dt, int mode)
	{
		float m = std::sqrt(x * x + y * y);
		if (m < 1e-4f) { reset(); return; }
		Resp r = resp(mode);
		float c = std::min(1.f, m);
		held = c > 0.95f ? held + dt : 0.f;
		float sp = r.edge + (r.fast - r.edge) * std::max(0.f, std::min(1.f, (held - 0.25f) / 0.5f));
		sp *= std::pow(c, r.power);
		float tx = x / m * sp, ty = y / m * sp;
		// slower than now, or the other way: at once
		bool build = r.tau > 0.f && sp > std::sqrt(vx * vx + vy * vy) && tx * vx + ty * vy >= 0.f;
		float k = build ? 1.f - std::exp(-dt / r.tau) : 1.f;
		vx += (tx - vx) * k; vy += (ty - vy) * k;
	}
};
