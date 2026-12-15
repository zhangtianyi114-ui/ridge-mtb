package main

import (
	"context"
	"sync/atomic"
	"testing"
	"time"
)

// A user can close a route card before the full-screen forecast opens. The
// initial caller and subsequent waiters should be independently cancellable.
func TestCancelledLookupStillServesOthers(t *testing.T) {
	entered := make(chan struct{})
	unblock := make(chan struct{})
	done := make(chan int, 1)
	var calls atomic.Int32
	s := newService(func(ctx context.Context, c cell) (forecast, error) {
		if c.Lat == 2 {
			return forecast{[]byte("unrelated"), time.Now().Add(time.Minute)}, nil
		}
		if calls.Add(1) == 1 {
			close(entered)
		}
		select {
		case <-ctx.Done():
			return forecast{}, ctx.Err()
		case <-unblock:
			return forecast{[]byte("shared"), time.Now().Add(time.Minute)}, nil
		}
	})
	c := cell{1, 1}
	first, cancel := context.WithCancel(context.Background())
	go func() { _, status := s.serve(first, c); done <- status }()
	<-entered
	cancel()
	select {
	case status := <-done:
		if status != 504 {
			t.Fatal("cancelled initiator blocked")
		}
	case <-time.After(time.Second):
		t.Fatal("initiator waited for provider")
	}
	brief, stop := context.WithTimeout(context.Background(), 15*time.Millisecond)
	defer stop()
	if _, status := s.serve(brief, c); status != 504 {
		t.Fatal("short-lived waiter")
	}
	if body, status := s.serve(context.Background(), cell{2, 1}); status != 200 || string(body) != "unrelated" {
		t.Fatal("other grid blocked")
	}
	close(unblock)
	if body, status := s.serve(context.Background(), c); status != 200 || string(body) != "shared" || calls.Load() != 1 {
		t.Fatal("shared request cancelled")
	}
}

func TestProviderTimeoutBackoffAndRecovery(t *testing.T) {
	now := testTime
	var calls atomic.Int32
	s := newService(func(ctx context.Context, c cell) (forecast, error) {
		if calls.Add(1) == 1 {
			<-ctx.Done()
			// A late successful response must not be cached.
			return forecast{[]byte("late"), now.Add(time.Hour)}, nil
		}
		return forecast{[]byte("recovered"), now.Add(time.Minute)}, nil
	})
	s.timeout = 20 * time.Millisecond
	s.now = func() time.Time { return now }
	c := cell{5, 1}
	for _, sec := range []int{0, 29} {
		now = testTime.Add(time.Duration(sec) * time.Second)
		if b, status := s.serve(context.Background(), c); b != nil || status != 504 || calls.Load() != 1 {
			t.Fatal("weak-network retry delay")
		}
	}
	now = testTime.Add(30 * time.Second)
	if b, status := s.serve(context.Background(), c); string(b) != "recovered" || status != 200 || calls.Load() != 2 {
		t.Fatal("no recovery")
	}
}

func TestDomesticCacheStopsAtSourceDeadline(t *testing.T) {
	now := testTime
	data := sample(28)
	data.Expires = now.Unix() + 120
	var calls atomic.Int32
	s := newService(func(context.Context, cell) (forecast, error) {
		calls.Add(1)
		return normalize(encode(data), now, true)
	})
	s.now = func() time.Time { return now }
	c := cell{11, 22}
	first, status := s.serve(context.Background(), c)
	if status != 200 {
		t.Fatal(status)
	}
	now = testTime.Add(119 * time.Second)
	if got, status := s.serve(context.Background(), c); status != 200 || string(got) != string(first) || calls.Load() != 1 {
		t.Fatal("lost original retrieved time")
	}
	now = testTime.Add(120 * time.Second)
	if body, status := s.serve(context.Background(), c); body != nil || status != 503 || calls.Load() != 2 {
		t.Fatal("served expired domestic data")
	}
}
