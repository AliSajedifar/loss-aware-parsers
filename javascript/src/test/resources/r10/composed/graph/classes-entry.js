import { Base, Stable } from './classes.js';
class Child extends Base {}
class SafeChild extends Stable {}
new Base();
new Stable();
