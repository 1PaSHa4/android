package engine

import ("math"; "time")

// Passive observations are lower bounds, not measured link capacity. Never decay
// the estimate merely because a link had no workload. No background speed tests.
func updateAdaptiveEstimate(sl *Slot,f Family) {
	for _,v:=range []struct{rate float64; peak *float64}{
		{sl.rateIn[f],&sl.adaptiveRx[f]},{sl.rateOut[f],&sl.adaptiveTx[f]},
	} {
		if v.rate >= 250000 {
			*v.peak=math.Max(*v.peak,v.rate)
		}
	}
}

// Called under s.mu. Direction-specific observed lower bounds are blended with
// system hints. A bounded latency penalty and exploration avoid starvation.
// This is a heuristic, not a promise of optimal throughput.
func (s *Scheduler) updateAdaptiveWeights(f Family,dt time.Duration) {
	now:=s.now()
	var pool []*Slot
	maxHint,maxObserved,minLatency:=0.0,0.0,math.Inf(1)
	for _,sl:=range s.slots {
		if !sl.present || sl.ip(f)==nil || sl.state[f]==stateDown || now.Before(sl.downUntil[f]) {continue}
		pool=append(pool,sl)
		maxHint=math.Max(maxHint,sl.base)
		obs:=sl.adaptiveRx[f];if s.uploading {obs=sl.adaptiveTx[f]}
		maxObserved=math.Max(maxObserved,obs)
		if sl.probeMS[f]>0 {minLatency=math.Min(minLatency,sl.probeMS[f])}
	}
	for _,sl:=range pool {
		target:=1.0
		if len(pool)>1 {
			hint:=1.0;if maxHint>0 {hint=math.Max(0.25,sl.base/maxHint)}
			obs:=sl.adaptiveRx[f];if s.uploading {obs=sl.adaptiveTx[f]}
			target=hint
			if obs>0 && maxObserved>0 {target=0.5*hint+0.5*obs/maxObserved}
			if sl.probeMS[f]>0 && !math.IsInf(minLatency,1) {
				target*=math.Max(0.65,math.Sqrt(math.Max(10,minLatency)/math.Max(10,sl.probeMS[f])))
			}
			target=math.Max(0.25,math.Min(1,target))
		}
		// At most ~10% per second; bounded even after a long scheduling pause.
		step:=math.Min(0.10,0.10*dt.Seconds())
		sl.weight[f]=math.Max(0.25,math.Min(1,sl.weight[f]+math.Max(-step,math.Min(step,target-sl.weight[f]))))
	}
}
