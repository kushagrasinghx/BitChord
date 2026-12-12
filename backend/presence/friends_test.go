package presence

import "testing"

func TestFriendStoreLifecycleAndPrivacy(t *testing.T) {
	store := NewFriendStore()
	alice := store.Register("Alice", nil, "", 1000)
	bob := store.Register("Bob", nil, "", 1000)

	if NormaliseFriendCode(alice.FriendCode) != alice.FriendCode {
		t.Fatalf("expected valid normalised friend code, got %q", alice.FriendCode)
	}

	status, _ := store.AddFriend(alice.Token, bob.FriendCode)
	if status != "requested" {
		t.Fatalf("expected requested, got %q", status)
	}

	ok, accepted := store.AcceptFriend(bob.Token, alice.FriendCode)
	if !ok || accepted == nil || accepted.FriendCode != alice.FriendCode {
		t.Fatalf("expected Bob to accept Alice's request")
	}

	store.Heartbeat(alice.Token, &SharedTrack{
		VideoId: "vid1",
		Title:   "De Mauka Zindagi",
		Artist:  "Nilotpal Bora",
	}, true, nil, 2000)

	_, friends, incoming := store.Snapshot(bob.Token)
	if len(incoming) != 0 || len(friends) != 1 {
		t.Fatalf("expected 1 friend and 0 incoming, got %d friends / %d incoming", len(friends), len(incoming))
	}
	wire := friends[0].ToFriendWire()
	if wire["isPlaying"] != true || wire["nowPlaying"] == nil {
		t.Fatalf("expected Alice's live track to be visible to Bob")
	}

	// Private session hides live playback while keeping profile intact.
	priv := true
	store.UpdateProfile(alice.Token, ProfileUpdate{PrivateSession: &priv}, 3000)
	wire = friends[0].ToFriendWire()
	if wire["isPlaying"] != false || wire["nowPlaying"] != nil {
		t.Fatalf("expected private session to redact nowPlaying")
	}

	if !store.RemoveFriend(bob.Token, alice.FriendCode) {
		t.Fatalf("expected RemoveFriend to succeed")
	}
	_, friends, _ = store.Snapshot(bob.Token)
	if len(friends) != 0 {
		t.Fatalf("expected 0 friends after removal, got %d", len(friends))
	}
}
