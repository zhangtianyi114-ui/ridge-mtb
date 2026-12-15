package main

import (
	"fmt"
	"testing"
	"time"
)

// Called by the two-account lifecycle test before the captain exits.
func exerciseOutings(t *testing.T, post func(session, string, int, any), one, other, two session, id int64) func() {
	t.Helper()
	plan := func(start int64, suffix int) string {
		return fmt.Sprintf(`{"action":"plan","id":%d,"title":"山径晨骑","meeting":"东门停车场","notes":"带水","start":%d,"clientId":"10000000-1111-4222-8333-44444444444%d"}`, id, start, suffix)
	}
	list := fmt.Sprintf(`{"action":"outings","id":%d}`, id)
	act := func(verb string, event int64) string {
		return fmt.Sprintf(`{"action":"%s","id":%d,"event":%d}`, verb, id, event)
	}
	soon := time.Now().Unix() + 3600
	var published, repeat struct{ Event int64 }
	var rides outingPage
	post(one, plan(123, 1), 400, nil)
	post(one, plan(soon, 1), 200, &published)
	post(other, plan(soon, 1), 200, &repeat)
	if published.Event <= 0 || repeat.Event != published.Event {
		t.Fatal("duplicate outing")
	}
	post(one, plan(soon+1, 1), 409, nil)
	post(two, list, 200, &rides)
	if len(rides.Items) != 1 || rides.Items[0].Meeting != "东门停车场" || rides.Items[0].Organizing || rides.Items[0].Attending || rides.Items[0].Count != 1 {
		t.Fatal("outing preview")
	}
	post(two, act("cancel", published.Event), 403, nil)
	post(two, act("attend", published.Event), 200, nil)
	post(two, act("attend", published.Event), 200, nil)
	post(other, list, 200, &rides)
	if len(rides.Items) != 1 || !rides.Items[0].Organizing || !rides.Items[0].Attending || rides.Items[0].Count != 2 {
		t.Fatal("signup count")
	}
	post(two, act("withdraw", published.Event), 200, nil)
	post(two, act("withdraw", published.Event), 200, nil)
	post(two, list, 200, &rides)
	if len(rides.Items) != 1 || rides.Items[0].Attending || rides.Items[0].Count != 1 {
		t.Fatal("withdrawal")
	}
	post(one, act("withdraw", published.Event), 409, nil)
	post(one, act("cancel", published.Event), 200, nil)
	post(other, act("cancel", published.Event), 200, nil)
	post(two, act("attend", published.Event), 409, nil)
	post(two, list, 200, &rides)
	if len(rides.Items) != 1 || !rides.Items[0].Canceled || rides.Items[0].Meeting != "" || rides.Items[0].Count != 0 {
		t.Fatal("canceled outing")
	}
	post(one, plan(soon-10, 2), 200, &published)
	post(two, plan(soon+10, 3), 200, &repeat)
	post(one, act("attend", repeat.Event), 200, nil)
	return func() {
		post(other, list, 403, nil)
		post(one, act("attend", repeat.Event), 403, nil)
		post(one, plan(soon, 4), 403, nil)
		post(two, list, 200, &rides)
		if len(rides.Items) != 3 || !rides.Items[0].Canceled || rides.Items[0].Event != published.Event ||
			rides.Items[2].Count != 1 || !rides.Items[2].Organizing {
			t.Fatal("membership exit cleanup")
		}
	}
}
func TestOutingInputs(t *testing.T) {
	for _, r := range []teamRequest{
		{Action: "plan", ID: 1, Client: testTeamKey, outingInput: outingInput{Title: "约骑", Start: 3600}},
		{Action: "plan", ID: 1, Client: testTeamKey, outingInput: outingInput{Title: "约骑", Meeting: "集合点", Start: -1}},
		{Action: "attend", ID: 1}, {Action: "cancel", ID: 1, outingInput: outingInput{Event: -2}},
		{Action: "withdraw", ID: 1, Cursor: 2, outingInput: outingInput{Event: 2}},
		{Action: "outings", ID: 1, outingInput: outingInput{Event: 3}},
		{Action: "list", outingInput: outingInput{Meeting: "x"}},
	} {
		if r.valid() {
			t.Fatal("invalid event accepted")
		}
	}
}
