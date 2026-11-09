import Card, * as UI from './Card.js';
const title = 'source';
export function Widget(props) {
  const value = props.value;
  return <section title={title}><Card {...props} onOpen={() => props.open(value)} /><UI.Panel value={value} /></section>;
}
export function shadow(Card) { return <Card />; }
