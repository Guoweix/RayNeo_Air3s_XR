(() => {
    const main = document.querySelector('main');
    const exit = document.querySelector('#exit');
    const left = document.createElement('div');
    const right = document.createElement('div');
    left.className = 'eye-page left-eye-page';
    right.className = 'eye-page right-eye-page';
    right.inert = true;
    main.before(left, right);
    left.append(main);

    const rightExit = exit.cloneNode(true);
    rightExit.removeAttribute('id');
    rightExit.classList.add('right-eye-exit');
    rightExit.inert = true;
    exit.after(rightExit);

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
        rightExit.hidden = exit.hidden;
    }
    new MutationObserver(syncPage).observe(main, {
        subtree: true, childList: true, attributes: true, characterData: true
    });
    new MutationObserver(() => { rightExit.hidden = exit.hidden; }).observe(exit, {
        attributes: true, attributeFilter: ['hidden']
    });
    main.addEventListener('input', syncPage);
    main.addEventListener('change', syncPage);
    left.addEventListener('scroll', () => {
        right.scrollTop = left.scrollTop;
        right.scrollLeft = left.scrollLeft;
    }, { passive: true });
    syncPage();
})();
