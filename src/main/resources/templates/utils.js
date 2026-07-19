// Utility functions

export function escapeHtml(text) {
    const map = {'&': '&amp;', '<': '&lt;', '>': '&gt;'};
    return String(text).replace(/[&<>]/g, m => map[m]);
}

export function escapeAttr(text) {
    const map = {'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#039;'};
    return String(text).replace(/[&<>"']/g, m => map[m]);
}

export function formatDiscoveredTime(discoveredAt) {
    if (!discoveredAt) return '—';
    const date = new Date(discoveredAt);
    const now = new Date();
    const days = Math.floor((now - date) / (1000 * 60 * 60 * 24));
    const minutes = Math.floor((now - date) / (1000 * 60));

    if (days > 0) {
        return days === 1 ? '1 day ago' : days + ' days ago';
    }
    if (minutes <= 30) return 'today just now';
    if (minutes < 60) return 'today ' + minutes + 'm ago';
    const hours = Math.floor(minutes / 60);
    const mins = minutes % 60;
    return mins === 0 ? 'today ' + hours + 'h ago' : 'today ' + hours + 'h ' + mins + 'm ago';
}

export function getAgeDaysClass(discoveredAt) {
    if (!discoveredAt) return '';
    const ageDays = Math.floor((Date.now() - new Date(discoveredAt).getTime()) / (1000 * 60 * 60 * 24));
    return ageDays <= 0 ? 'age-today' : (ageDays === 1 ? 'age-1' : (ageDays === 2 ? 'age-2' : (ageDays === 3 ? 'age-3' : 'age-4plus')));
}
