package witness

type Base struct { Value int }
type User struct { Base }
type Pointer struct { *Base }
func (u User) Read() int { return u.Value }
func Copy(u User) interface{} {
 return struct { User }{User: u}
}

var letters = []rune("abc")
func Bytes(s string) []byte { return []byte(s) }
