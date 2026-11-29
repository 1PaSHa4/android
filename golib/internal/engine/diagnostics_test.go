package engine

import (
	"context"
	"net"
	"testing"
	"time"

	"netmerge-android/internal/nics"
)

func TestDiagnosticSocketCounters(t *testing.T) {
	s := NewScheduler([]nics.Nic{{Name:"loop",IP:net.IPv4(127,0,0,1),Weight:1}})
	b := NewBalancer(s)
	ln,err := net.Listen("tcp4","127.0.0.1:0")
	if err != nil {t.Fatal(err)}
	defer ln.Close()
	c,err := b.DialPinned(context.Background(),"127.0.0.1",ln.Addr().(*net.TCPAddr).Port)
	if err != nil {t.Fatal(err)}
	defer c.Close()
	peer,err := ln.Accept()
	if err != nil {t.Fatal(err)}
	defer peer.Close()
	if _,err:=c.Write([]byte("test"));err!=nil {t.Fatal(err)}
	u,err:=b.ListenUDP(context.Background(),Fam4)
	if err!=nil {t.Fatal(err)}
	defer u.Close()
	s.setProbeResult(s.slots[0],Fam4,true,25*time.Millisecond)
	st:=s.Snapshot()[0]
	if st.TCPAttempts!=1 || st.TCPOpened!=1 || st.TCPErrors!=0 || st.UDPAttempts!=1 || st.UDPOpened!=1 || st.BytesOut!=4 || st.ProbeMS!=25 {t.Fatalf("unexpected diagnostic counters: %+v",st)}
	s.setProbeResult(s.slots[0],Fam4,false,0)
	if s.Snapshot()[0].ProbeMS!=0 {t.Fatal("failed probe kept old latency")}
}
