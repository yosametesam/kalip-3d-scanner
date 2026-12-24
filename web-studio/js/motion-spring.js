/**
 * Damped harmonic spring solver matching motiondivision/motion spring dynamics
 * and Emil Kowalski's animation guidelines (reduced-motion safe, interruptible velocity).
 */
export function prefersReducedMotion() {
  return typeof window !== "undefined" &&
    typeof window.matchMedia === "function" &&
    window.matchMedia("(prefers-reduced-motion: reduce)").matches;
}

export class SpringValue {
  constructor(initial = 0, config = {}) {
    this.value = initial;
    this.target = initial;
    this.velocity = 0;
    // Apple / Motion duration + bounce parameterization converted to stiffness/damping
    const duration = config.duration ?? 0.32;
    const bounce = Math.min(Math.max(config.bounce ?? 0.12, 0), 0.45);
    const omega = (2 * Math.PI) / Math.max(duration, 0.08);
    this.stiffness = config.stiffness ?? (omega * omega);
    this.damping = config.damping ?? (2 * (1 - bounce) * omega);
    this.mass = config.mass ?? 1;
    this.precision = config.precision ?? 0.001;
  }

  setTarget(nextTarget) {
    this.target = nextTarget;
    if (prefersReducedMotion()) {
      this.value = nextTarget;
      this.velocity = 0;
    }
  }

  snap(val) {
    this.value = val;
    this.target = val;
    this.velocity = 0;
  }

  step(dtSeconds) {
    if (prefersReducedMotion()) {
      this.value = this.target;
      this.velocity = 0;
      return this.value;
    }
    const dt = Math.min(Math.max(dtSeconds, 0.001), 0.04);
    const displacement = this.value - this.target;
    const force = -this.stiffness * displacement - this.damping * this.velocity;
    const accel = force / this.mass;
    this.velocity += accel * dt;
    this.value += this.velocity * dt;

    if (Math.abs(this.value - this.target) < this.precision && Math.abs(this.velocity) < this.precision) {
      this.value = this.target;
      this.velocity = 0;
    }
    return this.value;
  }

  get settled() {
    return this.value === this.target && this.velocity === 0;
  }
}

/**
 * Smoothly animates a numeric callback using SpringValue on requestAnimationFrame,
 * preserving velocity across rapid interruptions (e.g. switching quality presets quickly).
 */
export function createSpringDriver(initial, config, onUpdate) {
  const spring = new SpringValue(initial, config);
  let rafId = 0;
  let lastTs = 0;

  function tick(ts) {
    const dt = lastTs ? (ts - lastTs) / 1000 : 1 / 60;
    lastTs = ts;
    const v = spring.step(dt);
    onUpdate(v);
    if (!spring.settled) {
      rafId = requestAnimationFrame(tick);
    } else {
      rafId = 0;
      lastTs = 0;
    }
  }

  return {
    to(nextTarget) {
      spring.setTarget(nextTarget);
      if (spring.settled) {
        if (rafId) cancelAnimationFrame(rafId);
        rafId = 0;
        onUpdate(spring.value);
        return;
      }
      if (!rafId) {
        lastTs = 0;
        rafId = requestAnimationFrame(tick);
      }
    },
    snap(val) {
      if (rafId) cancelAnimationFrame(rafId);
      rafId = 0;
      spring.snap(val);
      onUpdate(val);
    },
    get current() {
      return spring.value;
    }
  };
}
