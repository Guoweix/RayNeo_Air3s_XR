(() => {
    const main = document.querySelector('main');
    const controls = document.querySelector('#video-controls') || document.querySelector('#exit');
    const left = document.createElement('div');
    const right = document.createElement('div');
    left.className = 'eye-page left-eye-page';
    right.className = 'eye-page right-eye-page';
    right.inert = true;
    main.before(left, right);
    left.append(main);

    const rightControls = controls.cloneNode(false);
    rightControls.removeAttribute('id');
    rightControls.classList.add(controls.id === 'exit' ? 'right-eye-exit' : 'right-eye-controls');
    rightControls.inert = true;
    controls.after(rightControls);

    function syncControls() {
        const copy = controls.cloneNode(true);
        for (const element of copy.querySelectorAll('[id]')) element.removeAttribute('id');
        rightControls.replaceChildren(...copy.childNodes);
        rightControls.hidden = controls.hidden;
    }

    function syncPage() {
        const copy = main.cloneNode(true);
        // Keep styling selectors intact while avoiding duplicate document IDs.
        for (const element of copy.querySelectorAll('[id]')) {
            element.dataset.mirrorId = element.id;
            element.removeAttribute('id');
        }
        const fields = main.querySelectorAll('input, textarea, select');
        copy.querySelectorAll('input, textarea, select').forEach((field, index) => {
            field.value = fields[index].value;
            if (field instanceof HTMLInputElement) field.checked = fields[index].checked;
        });
        right.replaceChildren(copy);
        right.scrollTop = left.scrollTop;
        right.scrollLeft = left.scrollLeft;
    }
    new MutationObserver(syncPage).observe(main, {
        subtree: true, childList: true, attributes: true, characterData: true
    });
    new MutationObserver(syncControls).observe(controls, {
        subtree: true, childList: true, characterData: true, attributes: true
    });
    main.addEventListener('input', syncPage);
    main.addEventListener('change', syncPage);
    left.addEventListener('scroll', () => {
        right.scrollTop = left.scrollTop;
        right.scrollLeft = left.scrollLeft;
    }, { passive: true });
    syncPage();
    syncControls();
})();
