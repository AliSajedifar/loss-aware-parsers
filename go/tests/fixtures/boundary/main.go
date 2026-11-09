package boundary

import db "example.invalid/dep/store"

func Use(a *db.A, b *db.B, w db.Wrapped) {
	a.Save()
	b.Save()
	w.Save()
	_ = a.ID
	_ = b.ID
}
