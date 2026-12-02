(() => {
    const controls = document.querySelector('#video-controls') || document.querySelector('#exit');
    let mirror;
    let observer;

    window.xrDeskStereoControls = enabled => {
        document.body.classList.toggle('stereo-page', enabled);
        if (!enabled) {
            observer?.disconnect();
            mirror?.remove();
            observer = mirror = null;
            return;
        }
        if (!controls || mirror) return;
        mirror = controls.cloneNode(false);
        mirror.removeAttribute('id');
        mirror.classList.add(controls.id === 'exit' ? 'right-eye-exit' : 'right-eye-controls');
        mirror.inert = true;
        controls.after(mirror);

        function sync() {
            const copy = controls.cloneNode(true);
            for (const element of copy.querySelectorAll('[id]')) element.removeAttribute('id');
            mirror.replaceChildren(...copy.childNodes);
            mirror.hidden = controls.hidden;
        }

        observer = new MutationObserver(sync);
        observer.observe(controls, {subtree: true, childList: true, attributes: true, characterData: true});
        sync();
    };
})();
