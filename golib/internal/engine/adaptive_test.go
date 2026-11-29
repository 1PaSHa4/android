package engine

import("net";"testing";"time";"netmerge-android/internal/nics")

func adaptiveFixture() *Scheduler {
	s:=NewScheduler([]nics.Nic{{Name:"wifi",IP:net.IPv4(127,0,0,1),Weight:1},{Name:"cell",IP:net.IPv4(127,0,0,2),Weight:0.31}})
	s.SetAdaptive()
	for _,sl:=range s.slots {s.SetState(sl,Fam4,true)}
	return s
}
func TestAdaptiveFloorAndExploration(t *testing.T) {
	s:=adaptiveFixture()
	w,c:=s.slots[0],s.slots[1]
	s.setProbeResult(w,Fam4,true,20*time.Millisecond)
	s.setProbeResult(c,Fam4,true,250*time.Millisecond)
	for i:=0;i<60;i++ {w.bytesIn[Fam4].Add(40000000);s.Tick(time.Second)}
	if c.weight[Fam4]<0.25 {t.Fatal("starvation floor violated")}
	// Even with no active competing connections, TCP exploration must occur.
	for i:=0;i<80;i++ {sl:=s.AcquireTCPFor(Fam4,nil);s.ReleaseFor(sl,Fam4)}
	if c.adaptivePicks[Fam4].Load()<1 {t.Fatal("no exploration of slower link")}
	s.SetState(c,Fam4,false)
	for i:=0;i<32;i++ {sl:=s.AcquireTCPFor(Fam4,nil);if sl!=w {t.Fatal("explored a failed link")};s.ReleaseFor(sl,Fam4)}
}
func TestAdaptiveDirectionAndIdle(t *testing.T) {
	s:=adaptiveFixture();w,c:=s.slots[0],s.slots[1]
	w.bytesIn[Fam4].Add(30000000);c.bytesIn[Fam4].Add(10000000)
	s.Tick(time.Second)
	for i:=0;i<10;i++ {w.bytesOut[Fam4].Add(1000000);c.bytesOut[Fam4].Add(10000000);s.Tick(time.Second)}
	if !s.uploading || c.adaptiveTx[Fam4]<=w.adaptiveTx[Fam4] {t.Fatal("upload estimate was not independent")}
	for i:=0;i<30;i++ {s.Tick(time.Second)}
	if c.adaptiveRx[Fam4]<9000000 || c.adaptiveTx[Fam4]<9000000 {t.Fatal("idle link lost its observations")}
}
