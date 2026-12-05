const container = document.getElementById('terminal');
const terminal = new Terminal({
    fontFamily: 'monospace', fontSize: 14, cursorBlink: true, scrollback: 2500,
    theme: { background: '#111c25', foreground: '#dae9f2', cursor: '#7fe1bd',
        selectionBackground: '#385964' }
});
const fit = new FitAddon.FitAddon();
terminal.loadAddon(fit);
terminal.open(container);
terminal.onResize(({rows, cols}) => DimenTerminal.size(rows, cols));
terminal.onData(data => DimenTerminal.input(data));
new ResizeObserver(() => fit.fit()).observe(container);
container.addEventListener('click', () => terminal.focus());
window.consoleOutput = encoded => terminal.write(Uint8Array.from(atob(encoded), char => char.charCodeAt(0)));
window.resetConsole = () => {
    terminal.reset();
    fit.fit();
    DimenTerminal.size(terminal.rows, terminal.cols);
};
fit.fit();
DimenTerminal.size(terminal.rows, terminal.cols);
DimenTerminal.ready();
