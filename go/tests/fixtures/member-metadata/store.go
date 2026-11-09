package store
type A struct { ID int }
type B struct { ID int }
func (*A) Save() {}
func (*B) Save() {}
type Wrapped struct { *A }
type Nested struct { Detail struct { ID int } }
