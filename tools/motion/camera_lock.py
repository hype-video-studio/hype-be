"""Optional locked-off camera for a single short portrait shot.

Estimate small camera drift from features that can be followed in both
directions for the whole shot. Use a single safe crop for every frame.
"""
import cv2 as cv
import numpy as np

WIDTH, HEIGHT = 432, 768
OUTPUT = 1080, 1920


def sample(image):
    h, w = image.shape[:2]
    # Match the center crop of the vertical output.
    x = max(0, (w - round(h * 9 / 16)) // 2)
    y = max(0, (h - round(w * 16 / 9)) // 2)
    return cv.resize(image[y:h - y, x:w - x], (WIDTH, HEIGHT),
                     interpolation=cv.INTER_AREA if w >= WIDTH else cv.INTER_CUBIC)


def gray(image):
    return cv.cvtColor(image, cv.COLOR_RGB2GRAY)


def path_for(reference, samples):
    height, width = reference.shape
    features = cv.goodFeaturesToTrack(reference, 660, .002, 7, blockSize=5)
    if features is None or len(features) < 20 or len(samples) < 3:
        return None
    options = dict(winSize=(21, 21), maxLevel=3)
    matches, enabled = [], []
    for frame in samples:
        small = gray(frame)
        dest, ok, error = cv.calcOpticalFlowPyrLK(reference, small, features, None, **options)
        back, seen, _ = cv.calcOpticalFlowPyrLK(small, reference, dest, None, **options)
        valid = (ok > 0) & (seen > 0) & (error < 24) & (np.linalg.norm(back - features, axis=2) < 1.25)
        matches.append(dest[:, 0])
        enabled.append(valid[:, 0])
    enabled = np.asarray(enabled)
    persistent = enabled.mean(axis=0) >= .90
    transforms = []
    for dest, valid in zip(matches, enabled):
        active = valid & persistent
        x, y = features[active, 0], dest[active]
        if len(x) < 15:
            return None
        pose, inliers = cv.estimateAffinePartial2D(x, y, ransacReprojThreshold=1.8, maxIters=600)
        if pose is None or not np.isfinite(pose).all() or inliers.sum() < max(13, len(x) * .5):
            return None
        stable = x[inliers[:, 0] > 0]
        # A narrow head or a single walking person cannot determine the camera.
        span = np.ptp(stable, axis=0) / (width, height)
        if not (span[0] > .65 or (span[0] > .5 and span[1] > .08) or (span[1] > .4 and span[0] > .33)):
            return None
        transforms.append(pose)
    path = np.array(transforms)
    corners = np.array([[0, 0, 1], [width, 0, 1], [0, height, 1], [width, height, 1]])
    drift = path @ corners.T - corners.T[:2]
    if (abs(drift).max() > width * .075 or abs(np.diff(drift, axis=0)).max() > width * .016
            or np.max(abs(path[:, 1, 0])) > .04):
        return None
    series = cv.GaussianBlur(path.reshape(-1, 6), (1, 5), .85, borderType=cv.BORDER_REPLICATE)
    return series.reshape(-1, 2, 3)


def safe_crop(path):
    corners = np.array([[0., 0., 1], [WIDTH, 0., 1], [0., HEIGHT, 1], [WIDTH, HEIGHT, 1]])
    poses = np.concatenate([np.eye(3)[None, :2], path])
    limits = np.array([WIDTH, HEIGHT])
    center = limits * .5
    # Fix the canvas once. Check all four corners for the entire path, including the source plate.
    for shrink in np.arange(.003, .055, .002):
        source = corners.copy()
        source[:, :2] = center + (corners[:, :2] - center) * (1. - shrink)
        edges = poses @ source.T
        low, high = edges.min(axis=(0, 2)), edges.max(axis=(0, 2))
        shift = (limits - high - low) * .5
        source[:, :2] += shift
        edges = poses @ source.T
        if np.all(edges >= 1.15) and np.all(edges.max(axis=(0, 2)) < limits - 1.15):
            crop = np.eye(3)
            crop[:2] *= 1. - shrink
            crop[:2, 2] = center * shrink + shift
            return crop
    return None


def warp(rgb, pose, size):
    return cv.warpAffine(rgb, pose[:2], size, flags=cv.WARP_INVERSE_MAP | cv.INTER_CUBIC,
                         borderMode=cv.BORDER_REPLICATE)


def scale_map(pose):
    scale = OUTPUT[0] / WIDTH
    result = pose[:2].copy()
    result[:, 2] = scale * pose[:2, 2] + (.5 * (scale - 1.)) * (1. - pose[:2, :2].sum(axis=1))
    return result


def soft(low, high, value):
    t = np.clip((value - low) / (high - low), 0., 1.)
    return t * t * (3. - 2. * t)


def plate_masks(photo, samples, path):
    def blur(image, sigma):
        return cv.GaussianBlur(image, (0, 0), sigma)
    expected = blur(photo, 1.75).astype("f")
    high, low = np.zeros_like(photo), np.full_like(photo, 255)
    height, width = photo.shape[:2]
    for img, pose in zip(samples, path):
        aligned = warp(img, pose, (width, height))
        band = blur(aligned, 1.75)
        np.maximum(high, band, out=high)
        np.minimum(low, band, out=low)
    edges = cv.morphologyEx(blur(gray(photo), .9), cv.MORPH_GRADIENT, np.ones((5, 5), "uint8"))
    contrast = np.minimum(65., blur(edges.astype("f"), 3.5))
    variation = (high - low).max(axis=2)
    error = np.maximum(abs(high - expected), abs(low - expected)).max(axis=2)
    stable = 1. - soft(7., 24., variation / (1. + contrast * .013))
    stable *= 1. - soft(13., 33., error / (1. + contrast * .007))
    structure = soft(5., 20., blur(contrast, 7.))
    safe = cv.erode(stable, np.ones((3, 3), "uint8"))
    # A wide feather hides seams, but it can also paint the outline of a
    # departing subject back over the revealed background. Require local
    # agreement with the plate even on the feathered edge.
    detail = blur(safe * structure, 2.8) * soft(.25, .70, blur(safe, 1.1))
    return detail, soft(6., 32., np.maximum(variation, error))


class LockedCamera:
    def __init__(self, path, crop, photo, mask):
        self.path = np.stack([scale_map(pose @ crop) for pose in path])
        self.photo = warp(photo, scale_map(crop), OUTPUT)
        small = warp(mask, crop, (WIDTH, HEIGHT))
        self.alpha = cv.resize(small, OUTPUT).clip(0., .95)
        self.inverse = 1. - self.alpha

    def apply(self, rgb, moment):
        step = float(moment) * (len(self.path) - 1)
        i = min(int(step), len(self.path) - 2)
        u = step - i
        pose = self.path[i] * (1. - u) + self.path[i + 1] * u
        corrected = warp(rgb, pose, OUTPUT)
        return cv.blendLinear(corrected, self.photo, self.inverse, self.alpha)


def prepare(photo, samples):
    if photo.shape != (OUTPUT[1], OUTPUT[0], 3):
        return None
    ref = sample(photo)
    path = path_for(gray(ref), samples)
    if path is None:
        return None
    crop = safe_crop(path)
    if crop is None:
        return None
    detail, _ = plate_masks(ref, samples, path)
    return LockedCamera(path, crop, photo, detail)



def from_photo(data, frames):
    from io import BytesIO
    from PIL import Image

    try:
        with Image.open(BytesIO(data), formats=["PNG"]) as opened:
            if opened.size != OUTPUT:
                return None
            photo = np.asarray(opened.convert("RGB"))
        return prepare(photo, [sample(frame) for frame in frames])
    except (cv.error, Image.DecompressionBombError):
        return None


BAND_HEIGHT = 612


class MotionArea:
    """Apply a local 16:9 render to a full-resolution portrait using fixed feathered edges."""
    partial = True

    def __init__(self, photo, top, path, matte):
        self.photo = photo
        self.top = top
        self.stabilized = path is not None
        self.path = None if path is None else np.stack([scale_map(p) for p in path])
        self.weight = matte
        self.inverse = 1. - matte

    def apply(self, rgb, moment):
        if self.path is not None:
            step = moment * (len(self.path) - 1)
            i = min(int(step), len(self.path) - 2)
            pose = self.path[i] + (self.path[i + 1] - self.path[i]) * (step - i)
            rgb = warp(rgb, pose, (OUTPUT[0], BAND_HEIGHT))
        output = self.photo.copy()
        area = output[self.top:self.top+BAND_HEIGHT]
        area[:] = cv.blendLinear(area, rgb, self.inverse, self.weight)
        return output


def guard_border(valid, disagreement):
    """Choose one safe blend line per exposed side for the whole shot."""
    width = valid.shape[1]
    # Exclude rows already outside the source after vertical translation.
    usable = valid[:, width // 2] >= .999
    if not usable.any():
        return valid
    for mask, cost in ((valid, disagreement), (valid[:, ::-1], disagreement[:, ::-1])):
        # Move the join towards the original portrait if it cuts through a
        # moving subject. Never give up more than a quarter of the strip.
        inset = int(np.argmax(mask[usable] >= .999, axis=1).max())
        if inset < 3:
            continue
        start, stop = inset + 5, min(width // 4, inset + max(30, 3 * inset))
        if stop <= start:
            continue
        columns = cv.GaussianBlur(cost[:, :stop + 7], (0, 0), 3.)[usable, start:stop]
        distance = np.arange(stop - start, dtype="f")
        edge = start + int(np.argmin(columns.mean(axis=0) + .001 * distance))
        mask[:, :edge + 6] *= soft(-5., 5., np.arange(edge + 6, dtype="f") - edge)
    return valid


def motion_area(data, frames, top):
    from io import BytesIO
    from PIL import Image

    if type(top) is not int or not 0 <= top <= OUTPUT[1] - BAND_HEIGHT or top % 2:
        raise ValueError("Invalid motion area")
    with Image.open(BytesIO(data), formats=["PNG"]) as opened:
        if opened.size != OUTPUT:
            raise ValueError("Full portrait required")
        photo = np.asarray(opened.convert("RGB"))
    # Feather inside the strip only. The rest of the photo remains untouched.
    y = np.arange(BAND_HEIGHT, dtype="f")
    matte = np.ones((BAND_HEIGHT, OUTPUT[0]), dtype="f")
    if top:
        matte *= soft(0., 82., y)[:, None]
    if top + BAND_HEIGHT != OUTPUT[1]:
        matte *= soft(0., 82., y[::-1])[:, None]
    try:
        size = WIDTH, round(BAND_HEIGHT * WIDTH / OUTPUT[0])
        ref = cv.resize(photo[top:top+BAND_HEIGHT], size, interpolation=cv.INTER_AREA)
        samples = [cv.resize(img, size, interpolation=cv.INTER_AREA) for img in frames]
        path = path_for(gray(ref), samples)
        if path is not None:
            fixed, disagreement = plate_masks(ref, samples, path)
            n = np.ones_like(fixed)
            valid = n.copy()
            for pose in path:
                good = cv.warpAffine(n, pose, size, flags=cv.WARP_INVERSE_MAP | cv.INTER_LINEAR)
                np.minimum(valid, good, out=valid)
            valid = guard_border(valid, disagreement)
            safe = cv.GaussianBlur(cv.erode(valid, np.ones((3, 3), "uint8")), (0, 0), 2.)
            matte *= cv.resize(safe * (1. - fixed.clip(0., .96)), matte.shape[::-1])
    except cv.error:
        path = None
    return MotionArea(photo, top, path, matte)
