package main

import (
	"context"
	"time"

	"github.com/polymorfa/hypermeow"
	"github.com/polymorfa/hypermeow/types"
	"github.com/polymorfa/hypermeow/types/events"
)

// Offers older than this were replayed from the server's offline queue: nobody can answer them.
const staleOfferAge = 30 * time.Second

const acceptedElsewhere = "accepted_elsewhere"

// missedCalls collects calls that came while the app was not running. It is used only from
// the whatsmeow event handler, which is called sequentially.
type missedCalls struct {
	pending map[string]events.CallOffer
}

func (m *missedCalls) handle(ctx context.Context, wa *whatsmeow.Client, evt any) {
	switch e := evt.(type) {
	case *events.CallOffer:
		if time.Since(e.Timestamp) < staleOfferAge {
			return
		}
		if e.Data != nil && e.Data.AttrGetter().OptionalString("terminate_reason") == acceptedElsewhere {
			return
		}
		if m.pending == nil {
			m.pending = map[string]events.CallOffer{}
		}
		m.pending[e.CallID] = *e
	case *events.CallTerminate:
		if e.Reason == acceptedElsewhere {
			delete(m.pending, e.CallID)
		}
	case *events.OfflineSyncCompleted:
		for _, offer := range m.pending {
			reportMissed(ctx, wa, offer.CallCreator, offer.Timestamp, offer.Data != nil && hasVideo(offer))
		}
		m.pending = nil
	}
}

func hasVideo(offer events.CallOffer) bool {
	_, ok := offer.Data.GetOptionalChildByTag("video")
	return ok
}

func reportMissed(ctx context.Context, wa *whatsmeow.Client, from types.JID, at time.Time, video bool) {
	id := from.ToNonAD()
	if id.Server == types.DefaultUserServer {
		if lid, err := wa.Store.LIDs.GetLIDForPN(ctx, id); err == nil && !lid.IsEmpty() {
			id = lid
		}
	}
	event("missed", map[string]any{
		"id": id.String(), "name": displayName(ctx, wa, id), "time": at.UnixMilli(), "video": video,
	})
}
