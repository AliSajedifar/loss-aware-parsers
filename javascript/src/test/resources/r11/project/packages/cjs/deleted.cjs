module.exports = { run: function original() {}, safe: function safe() {} };
delete module.exports.run;
exports.detached = function detached() {};
